package dao;

import extra.config.ConexionBD;
import extra.config.ConfiguracionServidor;
import extra.http.ApiException;
import extra.seguridad.CifradoDatos;
import extra.servicio.CorreoResend;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;

/** Persistencia del código de recuperación y cambio de contraseña. */
public final class RecuperacionDAO {
    private static final SecureRandom ALEATORIO = new SecureRandom();
    private RecuperacionDAO() { }

    public static void solicitar(String username) throws SQLException {
        String email = ConfiguracionServidor.obtener("PAPELERIA_RECOVERY_EMAIL", "").trim();
        if (email.isBlank()) {
            throw new ApiException(503, "El correo de recuperación no está configurado. Falta PAPELERIA_RECOVERY_EMAIL en el backend.");
        }
        try (Connection conexion = ConexionBD.obtenerConexion()) {
            int id = 0;
            try (PreparedStatement ps = conexion.prepareStatement(
                    "SELECT id_usuario FROM usuarios WHERE username_busqueda = ? AND activo = true")) {
                ps.setString(1, CifradoDatos.indiceUsuario(username));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        id = rs.getInt("id_usuario");
                    }
                }
            }
            if (id == 0) return;

            String codigo = String.format("%06d", ALEATORIO.nextInt(1_000_000));
            LocalDateTime ahora = LocalDateTime.now();
            try (PreparedStatement invalidar = conexion.prepareStatement(
                    "UPDATE codigos_acceso SET usado = true WHERE id_usuario = ? AND usado = false")) {
                invalidar.setInt(1, id);
                invalidar.executeUpdate();
            }
            try (PreparedStatement insertar = conexion.prepareStatement(
                    "INSERT INTO codigos_acceso (id_usuario, codigo_hash, generado_en, expira_en, usado) "
                            + "VALUES (?, ?, ?, ?, false)")) {
                insertar.setInt(1, id);
                insertar.setString(2, hash(codigo));
                insertar.setTimestamp(3, Timestamp.valueOf(ahora));
                insertar.setTimestamp(4, Timestamp.valueOf(ahora.plusMinutes(10)));
                insertar.executeUpdate();
            }
            CorreoResend.enviarCodigo(email, codigo);
        }
    }

    public static void restablecer(String username, String codigo, String nuevaContrasena) throws SQLException {
        try (Connection conexion = ConexionBD.obtenerConexion()) {
            conexion.setAutoCommit(false);
            try {
                int id;
                try (PreparedStatement ps = conexion.prepareStatement(
                        "SELECT u.id_usuario FROM usuarios u JOIN codigos_acceso c ON c.id_usuario = u.id_usuario "
                                + "WHERE u.username_busqueda = ? AND u.activo = true AND c.codigo_hash = ? "
                                + "AND c.usado = false AND c.expira_en > CURRENT_TIMESTAMP "
                                + "ORDER BY c.generado_en DESC LIMIT 1")) {
                    ps.setString(1, CifradoDatos.indiceUsuario(username));
                    ps.setString(2, hash(codigo));
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new ApiException(400, "El código no es válido o ya expiró.");
                        id = rs.getInt(1);
                    }
                }
                try (PreparedStatement ps = conexion.prepareStatement(
                        "UPDATE usuarios SET password_hash = ? WHERE id_usuario = ? AND activo = true")) {
                    ps.setString(1, CifradoDatos.cifrarContrasena(nuevaContrasena));
                    ps.setInt(2, id);
                    if (ps.executeUpdate() != 1) throw new ApiException(400, "No fue posible actualizar la contraseña.");
                }
                try (PreparedStatement ps = conexion.prepareStatement(
                        "UPDATE codigos_acceso SET usado = true WHERE id_usuario = ? AND codigo_hash = ?")) {
                    ps.setInt(1, id);
                    ps.setString(2, hash(codigo));
                    ps.executeUpdate();
                }
                conexion.commit();
            } catch (RuntimeException | SQLException ex) {
                try { conexion.rollback(); } catch (SQLException rollback) { ex.addSuppressed(rollback); }
                throw ex;
            } finally {
                try { conexion.setAutoCommit(true); } catch (SQLException ignored) { }
            }
        }
    }

    private static String hash(String texto) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(texto.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException ex) {
            throw new IllegalStateException("No fue posible proteger el código.", ex);
        }
    }
}
