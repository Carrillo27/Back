package extra.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/** Un único pool por despliegue, compartido por todos los DAO. */
public final class ConexionBD {
    private static HikariDataSource dataSource;
    private static boolean cerrado;

    private ConexionBD() { }

    private static String configuracion(String nombre, String predeterminado) {
        return ConfiguracionServidor.obtener(nombre, predeterminado);
    }

    private static int entero(String nombre, int predeterminado) {
        return Integer.parseInt(configuracion(nombre, Integer.toString(predeterminado)));
    }

    private static synchronized HikariDataSource pool() throws SQLException {
        if (cerrado) throw new SQLException("El pool de conexiones está cerrado.", "08003");
        if (dataSource != null) return dataSource;
        try {
            String password = configuracion("PAPELERIA_DB_PASSWORD", null);
            if (password == null || password.isBlank()) {
                throw new SQLException("Configura PAPELERIA_DB_PASSWORD en Render o en bank-render-nueva.properties.", "08001");
            }
            int maximo = entero("PAPELERIA_POOL_MAX", 10);
            int minimo = entero("PAPELERIA_POOL_MIN_IDLE", 2);
            if (maximo < 1 || minimo < 0 || minimo > maximo) {
                throw new IllegalArgumentException("Se requiere 0 <= mínimo <= máximo y máximo >= 1.");
            }
            HikariConfig config = new HikariConfig();
            config.setPoolName("PapeleriaPool");
            config.setJdbcUrl(configuracion("PAPELERIA_DB_URL", "jdbc:postgresql://dpg-dca6tp97lnhs73aho850-a.oregon-postgres.render.com:5432/papeleria_sol?sslmode=require"));
            config.setUsername(configuracion("PAPELERIA_DB_USER", "papeleria_admin"));
            config.setPassword(password);
            config.setDriverClassName("org.postgresql.Driver");
            config.setMaximumPoolSize(maximo);
            config.setMinimumIdle(minimo);
            config.setIdleTimeout(30_000);
            config.setConnectionTimeout(20_000);
            config.setValidationTimeout(5_000);
            config.setMaxLifetime(1_800_000);
            config.setAutoCommit(true);
            // Propiedades de pgJDBC, no las opciones de caché de MySQL del ejemplo.
            config.addDataSourceProperty("preparedStatementCacheQueries", "250");
            config.addDataSourceProperty("preparedStatementCacheSizeMiB", "5");
            dataSource = new HikariDataSource(config);
            return dataSource;
        } catch (RuntimeException e) {
            throw new SQLException("No fue posible inicializar el pool de PostgreSQL.", "08001", e);
        }
    }

    public static void iniciarPool() throws SQLException {
        pool();
    }

    /** close() devuelve la conexión al pool; los DAO conservan su try-with-resources. */
    public static Connection obtenerConexion() throws SQLException {
        Connection conexion = pool().getConnection();
        try {
            configurarZonaHoraria(conexion);
            registrarUsuarioApp(conexion);
            RecuperacionSchema.asegurar(conexion);
            return conexion;
        } catch (SQLException e) {
            try { conexion.close(); } catch (SQLException cierre) { e.addSuppressed(cierre); }
            throw e;
        }
    }

    /**
     * La aplicación muestra y filtra ventas con la fecha local de la sucursal.
     * PostgreSQL suele ejecutarse en UTC en Render; si no fijamos la sesión,
     * las ventas realizadas por la tarde pueden aparecer en el día siguiente.
     * Se permite sobrescribir la zona con PAPELERIA_DB_TIMEZONE.
     */
    private static void configurarZonaHoraria(Connection conexion) throws SQLException {
        String zona = configuracion("PAPELERIA_DB_TIMEZONE", "America/Mexico_City");
        try (PreparedStatement ps = conexion.prepareStatement("SELECT set_config('TimeZone', ?, false)")) {
            ps.setString(1, zona);
            ps.execute();
        }
    }

    /** Sobrescribe SIEMPRE el contexto de auditoría al prestar una conexión reutilizada. */
    private static void registrarUsuarioApp(Connection conexion) throws SQLException {
        String usuarioApp = UsuarioActual.obtener();
        try (PreparedStatement ps = conexion.prepareStatement("SELECT set_config('app.usuario', ?, false)")) {
            ps.setString(1, usuarioApp == null ? "" : extra.seguridad.CifradoDatos.cifrar(usuarioApp, "auditoria.hist_usuario_app"));
            ps.execute();
        }
    }

    /** Se invoca al retirar o apagar la aplicación; no permite reabrir el pool retirado. */
    public static synchronized void cerrarPool() {
        cerrado = true;
        if (dataSource != null) dataSource.close();
    }
}
