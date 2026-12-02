package extra.config;

import java.sql.Connection;
import java.sql.SQLException;

/** Migración aditiva y segura para el flujo de recuperación por correo. */
public final class RecuperacionSchema {
    private static boolean lista;
    private RecuperacionSchema() { }

    public static synchronized void asegurar(Connection conexion) throws SQLException {
        if (lista) return;
        try (var st = conexion.createStatement()) {
            st.executeUpdate("ALTER TABLE usuarios ADD COLUMN IF NOT EXISTS correo_recuperacion text");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS codigos_acceso ("
                    + "id_codigo serial PRIMARY KEY, id_usuario integer NOT NULL REFERENCES usuarios(id_usuario) ON DELETE CASCADE, "
                    + "codigo_hash text NOT NULL, generado_en timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                    + "expira_en timestamp NOT NULL, usado boolean NOT NULL DEFAULT false)");
            st.executeUpdate("CREATE INDEX IF NOT EXISTS ix_codigos_acceso_usuario ON codigos_acceso (id_usuario, usado, expira_en)");
        }
        lista = true;
    }
}
