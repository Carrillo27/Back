package extra.config;

import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import jakarta.servlet.annotation.WebListener;
import java.sql.SQLException;

/** Gestiona el pool una vez por aplicación, no una vez por servlet. */
@WebListener
public class AppContextListener implements ServletContextListener {
    @Override
    public void contextInitialized(ServletContextEvent event) {
        try {
            configurarCookieSesion(event);
            ConexionBD.iniciarPool();
            try (var conexion = ConexionBD.obtenerConexion()) { extra.seguridad.CifradoDatos.comprobar(conexion); }
            event.getServletContext().log("Pool de PostgreSQL inicializado.");
        } catch (SQLException e) {
            ConexionBD.cerrarPool();
            throw new IllegalStateException("No se pudo iniciar el pool de PostgreSQL. Revisa la configuración del servidor.", e);
        }
    }

    /** Configura una sola cookie compatible con frontend local/Cloudflare y Render. */
    private static void configurarCookieSesion(ServletContextEvent event) {
        var cookie = event.getServletContext().getSessionCookieConfig();
        boolean segura = cookieSegura();
        cookie.setName("PAPELERIA2SESSION");
        cookie.setPath("/papeleria-api");
        cookie.setHttpOnly(true);
        cookie.setSecure(segura);
        cookie.setAttribute("SameSite", segura ? "None" : "Lax");
    }

    private static boolean cookieSegura() {
        String configurada = System.getenv("PAPELERIA_COOKIE_SECURE");
        if (configurada != null && !configurada.isBlank()) return Boolean.parseBoolean(configurada);
        // En Render esta variable ya existe para permitir el frontend local y
        // Cloudflare; en una instalación local sin CORS se usa HTTP normal.
        String origenes = System.getenv("PAPELERIA_FRONTEND_ORIGINS");
        return origenes != null && !origenes.isBlank();
    }

    @Override
    public void contextDestroyed(ServletContextEvent event) {
        ConexionBD.cerrarPool();
    }
}
