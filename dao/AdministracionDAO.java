package dao;

import extra.http.ApiException;
import extra.seguridad.CifradoDatos;

import extra.config.ConexionBD;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Usuarios de la sucursal, roles y asignación de permisos. */
public class AdministracionDAO {
    private static final String USUARIO = """
            SELECT u.id_usuario AS "idUsuario", u.username, u.nombres, u.apellido_paterno AS "apellidoPaterno",
                   u.apellido_materno AS "apellidoMaterno", u.id_rol AS "idRol", r.nombre AS rol, u.activo
            FROM usuarios u INNER JOIN roles r ON r.id_rol = u.id_rol""";

    public List<Map<String, Object>> usuarios(int sucursal, String busqueda) throws SQLException {
        return CifradoDatos.usuarios(Jdbc.consultar(USUARIO + " WHERE u.id_sucursal = ?", sucursal), busqueda);
    }

    public Map<String, Object> usuario(int sucursal, int id) throws SQLException {
        return CifradoDatos.usuario(Jdbc.uno(USUARIO + " WHERE u.id_sucursal = ? AND u.id_usuario = ?", sucursal, id));
    }

    public int crearUsuario(int sucursal, int rol, String username, String contrasena, String nombres,
            String paterno, String materno) throws SQLException {
        return (Integer) Jdbc.uno("""
                INSERT INTO usuarios (id_rol, id_sucursal, username, username_busqueda, password_hash, nombres,
                    apellido_paterno, apellido_materno)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                RETURNING id_usuario AS id""", rol, sucursal, CifradoDatos.cifrar(username, "usuarios.username"), CifradoDatos.indiceUsuario(username), extra.seguridad.CifradoDatos.cifrarContrasena(contrasena),
                CifradoDatos.cifrar(nombres, "usuarios.nombres"), CifradoDatos.cifrar(paterno, "usuarios.apellido_paterno"), CifradoDatos.cifrar(materno, "usuarios.apellido_materno"))
                .get("id");
    }

    public boolean actualizarUsuario(int sucursal, int id, int rol, String nombres, String paterno,
            String materno) throws SQLException {
        return Jdbc.ejecutar("""
                UPDATE usuarios SET id_rol = ?, nombres = ?, apellido_paterno = ?, apellido_materno = ?
                WHERE id_sucursal = ? AND id_usuario = ?""", rol, CifradoDatos.cifrar(nombres, "usuarios.nombres"), CifradoDatos.cifrar(paterno, "usuarios.apellido_paterno"),
                CifradoDatos.cifrar(materno, "usuarios.apellido_materno"), sucursal, id) > 0;
    }

    public boolean estadoUsuario(int sucursal, int id, boolean activo) throws SQLException {
        return Jdbc.ejecutar("UPDATE usuarios SET activo = ? WHERE id_sucursal = ? AND id_usuario = ?",
                activo, sucursal, id) > 0;
    }

    public boolean cambiarContrasena(int sucursal, int id, String contrasena) throws SQLException {
        return Jdbc.ejecutar("""
                UPDATE usuarios SET password_hash = ?
                WHERE id_sucursal = ? AND id_usuario = ?""", extra.seguridad.CifradoDatos.cifrarContrasena(contrasena), sucursal, id) > 0;
    }

    // ---- Roles y permisos ----
    private static final String ROL = """
            SELECT r.id_rol AS "idRol", r.nombre,
                   (SELECT COUNT(*) FROM usuarios u WHERE u.id_rol = r.id_rol) AS usuarios,
                   (SELECT COUNT(*) FROM roles_permisos rp WHERE rp.id_rol = r.id_rol) AS permisos
            FROM roles r""";

    public List<Map<String, Object>> roles() throws SQLException {
        asegurarRolesBase();
        return Jdbc.consultar(ROL + " ORDER BY r.nombre");
    }

    public Map<String, Object> rol(int id) throws SQLException {
        return Jdbc.uno(ROL + " WHERE r.id_rol = ?", id);
    }

    public int crearRol(String nombre) throws SQLException {
        String nombreBase = nombreRol(nombre);
        if (Jdbc.uno("SELECT id_rol FROM roles WHERE lower(nombre) = lower(?)", nombreBase) != null) {
            throw new ApiException(409, "Ese rol ya existe.");
        }
        return (Integer) Jdbc.uno("INSERT INTO roles (nombre) VALUES (?) RETURNING id_rol AS id", nombreBase).get("id");
    }

    public boolean actualizarRol(int id, String nombre) throws SQLException {
        String nombreBase = nombreRol(nombre);
        Map<String, Object> actual = Jdbc.uno("SELECT nombre FROM roles WHERE id_rol = ?", id);
        if (actual == null) return false;
        String nombreActual = String.valueOf(actual.get("nombre"));
        if (("Administrador".equalsIgnoreCase(nombreActual) || "Trabajador".equalsIgnoreCase(nombreActual))
                && !nombreActual.equalsIgnoreCase(nombreBase)) {
            throw new ApiException(409, "Los roles Administrador y Trabajador no se pueden renombrar.");
        }
        if (Jdbc.uno("SELECT id_rol FROM roles WHERE lower(nombre) = lower(?) AND id_rol <> ?", nombreBase, id) != null) {
            throw new ApiException(409, "Ese rol ya existe.");
        }
        return Jdbc.ejecutar("UPDATE roles SET nombre = ? WHERE id_rol = ?", nombreBase, id) > 0;
    }

    private static String nombreRol(String nombre) {
        String valor = nombre == null ? "" : nombre.trim();
        if (valor.length() < 2 || valor.length() > 50) {
            throw new ApiException(400, "El nombre del rol debe tener entre 2 y 50 caracteres.");
        }
        if ("Administrador".equalsIgnoreCase(valor)) return "Administrador";
        if ("Trabajador".equalsIgnoreCase(valor)) return "Trabajador";
        return valor;
    }

    /** Garantiza que una instalación existente tenga los dos roles operativos. */
    private void asegurarRolesBase() throws SQLException {
        Jdbc.ejecutar("""
                INSERT INTO roles (nombre)
                SELECT base.nombre
                FROM (VALUES ('Administrador'), ('Trabajador')) AS base(nombre)
                WHERE NOT EXISTS (
                    SELECT 1 FROM roles r WHERE LOWER(r.nombre) = LOWER(base.nombre)
                )""");
    }

    /**
     * Elimina un rol que ya no tenga usuarios asignados. Los permisos asociados
     * se eliminan primero para no dejar filas huérfanas en roles_permisos.
     * Los dos roles operativos se conservan siempre.
     */
    public boolean eliminarRol(int id) throws SQLException {
        try (Connection conexion = ConexionBD.obtenerConexion()) {
            conexion.setAutoCommit(false);
            try {
                Map<String, Object> rol = Jdbc.uno(conexion,
                        "SELECT nombre, (SELECT COUNT(*) FROM usuarios WHERE id_rol = r.id_rol) AS usuarios "
                                + "FROM roles r WHERE r.id_rol = ?", id);
                if (rol == null) return false;
                String nombre = String.valueOf(rol.get("nombre"));
                if ("Administrador".equalsIgnoreCase(nombre) || "Trabajador".equalsIgnoreCase(nombre)) {
                    throw new ApiException(409, "Los roles Administrador y Trabajador no se pueden eliminar.");
                }
                Number usuarios = (Number) rol.get("usuarios");
                if (usuarios != null && usuarios.intValue() > 0) {
                    throw new ApiException(409, "No se puede eliminar un rol que tiene usuarios asignados.");
                }
                Jdbc.ejecutar(conexion, "DELETE FROM roles_permisos WHERE id_rol = ?", id);
                boolean eliminado = Jdbc.ejecutar(conexion, "DELETE FROM roles WHERE id_rol = ?", id) > 0;
                conexion.commit();
                return eliminado;
            } catch (SQLException | RuntimeException error) {
                try {
                    conexion.rollback();
                } catch (SQLException rollback) {
                    error.addSuppressed(rollback);
                }
                throw error;
            }
        }
    }

    /**
     * Crea los permisos base de los módulos laterales que falten en la base de datos.
     */
    private static final String SQL_ASEGURAR_PERMISOS = """
            INSERT INTO permisos (clave, descripcion)
            SELECT v.clave, v.descripcion FROM (VALUES
                ('ventas.cobrar',        'Caja y equipos de cómputo'),
                ('servicios.configurar', 'Servicios'),
                ('corte_caja.ver',       'Corte de caja'),
                ('reportes.ver',         'Reportes'),
                ('inventario.ver',       'Productos'),
                ('usuarios.administrar', 'Administración'),
                ('proveedores.ver',      'Proveedores'),
                ('reportes.generar',     'Generar reportes'),
                ('tickets.generar',      'Generar tickets'),
                ('productos.eliminar',   'Eliminar productos')
            ) AS v(clave, descripcion)
            WHERE NOT EXISTS (SELECT 1 FROM permisos p WHERE p.clave = v.clave)""";

    private void asegurarPermisosBase() throws SQLException {
        Jdbc.ejecutar(SQL_ASEGURAR_PERMISOS);
    }

    public List<Map<String, Object>> permisos() throws SQLException {
        asegurarPermisosBase();
        return Jdbc.consultar("""
                SELECT id_permiso AS "idPermiso", clave, descripcion FROM permisos ORDER BY clave""");
    }

    public List<Map<String, Object>> permisosDeRol(int rol) throws SQLException {
        return Jdbc.consultar("""
                SELECT p.id_permiso AS "idPermiso", p.clave, p.descripcion FROM roles_permisos rp
                INNER JOIN permisos p ON p.id_permiso = rp.id_permiso WHERE rp.id_rol = ? ORDER BY p.clave""", rol);
    }

    /** Devuelve las claves de permiso asignadas al rol; Administrador siempre conserva usuarios.administrar. */
    public static List<String> clavesPermisosDeRol(int idRol) throws SQLException {
        Map<String, Object> rol = Jdbc.uno("SELECT nombre FROM roles WHERE id_rol = ?", idRol);
        List<Map<String, Object>> filas = Jdbc.consultar("""
                SELECT p.clave
                FROM roles_permisos rp
                INNER JOIN permisos p ON p.id_permiso = rp.id_permiso
                WHERE rp.id_rol = ?
                ORDER BY p.clave""", idRol);
        List<String> claves = new ArrayList<>(filas.size() + 1);
        for (Map<String, Object> fila : filas) {
            claves.add(String.valueOf(fila.get("clave")));
        }
        if (rol != null && "Administrador".equalsIgnoreCase(String.valueOf(rol.get("nombre")))
                && !claves.contains("usuarios.administrar")) {
            claves.add("usuarios.administrar");
        }
        return claves;
    }

    public static String nombreDeRol(int idRol) throws SQLException {
        Map<String, Object> rol = Jdbc.uno("SELECT nombre FROM roles WHERE id_rol = ?", idRol);
        return rol == null ? null : String.valueOf(rol.get("nombre"));
    }

    /** Reemplaza todos los permisos del rol en una sola transacción. */
    public void asignarPermisos(int rol, List<Integer> permisos) throws SQLException {
        try (Connection conexion = ConexionBD.obtenerConexion()) {
            conexion.setAutoCommit(false);
            try {
                Map<String, Object> infoRol = Jdbc.uno(conexion,
                        "SELECT nombre FROM roles WHERE id_rol = ?", rol);
                if (infoRol != null && "Administrador".equalsIgnoreCase(String.valueOf(infoRol.get("nombre")))) {
                    Jdbc.ejecutar(conexion, SQL_ASEGURAR_PERMISOS);
                    Map<String, Object> permAdmin = Jdbc.uno(conexion,
                            "SELECT id_permiso AS id FROM permisos WHERE clave = 'usuarios.administrar'");
                    if (permAdmin != null && !permisos.contains(((Number) permAdmin.get("id")).intValue())) {
                        throw new ApiException(400,
                                "El rol Administrador debe conservar el acceso al módulo de Administración.");
                    }
                }
                Jdbc.ejecutar(conexion, "DELETE FROM roles_permisos WHERE id_rol = ?", rol);
                for (int permiso : permisos) {
                    Jdbc.ejecutar(conexion, "INSERT INTO roles_permisos (id_rol, id_permiso) VALUES (?, ?)",
                            rol, permiso);
                }
                conexion.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    conexion.rollback();
                } catch (SQLException rollback) {
                    e.addSuppressed(rollback);
                }
                throw e;
            }
        }
    }
}
