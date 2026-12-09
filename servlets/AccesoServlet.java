package servlets;

import extra.http.ApiException;
import extra.http.EntradaJson;
import extra.http.SesionServlet;

import dao.AdministracionDAO;
import dao.UsuarioDAO;
import modelos.Usuario;
import jakarta.json.JsonObject;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.SQLException;
import java.util.Map;

@WebServlet(name = "AccesoServlet", urlPatterns = {"/api/salud", "/api/auth/*"})
public class AccesoServlet extends JsonServlet {
    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            prepararPeticion(request, response);
            if ("/api/salud".equals(request.getServletPath())) {
                ok(response, Map.of("estado", "ok", "aplicacion", "Papeleria Sol API"));
            } else if ("/me".equals(request.getPathInfo())) {
                Usuario actual = SesionServlet.usuario(request);
                actual.setRol(AdministracionDAO.nombreDeRol(actual.getIdRol()));
                actual.setPermisos(AdministracionDAO.clavesPermisosDeRol(actual.getIdRol()));
                ok(response, actual);
            } else {
                json(response, HttpServletResponse.SC_NOT_FOUND, Map.of("mensaje", "La ruta solicitada no existe."));
            }
        } catch (Exception ex) {
            manejarError(response, ex);
        }
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            prepararPeticion(request, response);
            if ("/login".equals(request.getPathInfo())) iniciar(request, response);
            else if ("/logout".equals(request.getPathInfo())) salir(request, response);
            else json(response, HttpServletResponse.SC_NOT_FOUND, Map.of("mensaje", "La ruta solicitada no existe."));
        } catch (Exception ex) {
            manejarError(response, ex);
        }
    }

    private void iniciar(HttpServletRequest request, HttpServletResponse response) throws IOException, SQLException {
        JsonObject body = leerObjeto(request);
        String username = EntradaJson.texto(body, "username", 40).trim();
        String password = EntradaJson.texto(body, "password", 200);
        Usuario usuario = new UsuarioDAO().autenticar(username, password);
        if (usuario == null || !usuario.isValidoParaOperar()) {
            throw new ApiException(HttpServletResponse.SC_UNAUTHORIZED, "Usuario o contraseña incorrectos.");
        }
        if (request.getSession(false) != null) request.getSession(false).invalidate();

        usuario.setPermisos(AdministracionDAO.clavesPermisosDeRol(usuario.getIdRol()));
        var sesion = request.getSession(true);
        sesion.setAttribute(SesionServlet.USUARIO, usuario);
        request.changeSessionId();
        asegurarCookieAlojada(request, response, sesion.getId());
        ok(response, usuario);
    }

    /**
     * GlassFish 8 genera la cookie de sesión, pero no conserva SameSite desde
     * SessionCookieConfig. En producción la API vive en Render y el frontend
     * en Cloudflare, por lo que el navegador exige SameSite=None junto con
     * Secure para enviar la sesión entre ambos orígenes.
     */
    private static void asegurarCookieAlojada(HttpServletRequest request,
            HttpServletResponse response, String idSesion) {
        if (!cookieSegura()) return;
        String ruta = request.getContextPath();
        if (ruta == null || ruta.isBlank()) ruta = "/";
        response.setHeader("Set-Cookie", "PAPELERIA2SESSION=" + idSesion
                + "; Path=" + ruta + "; Secure; HttpOnly; SameSite=None");
    }

    private static boolean cookieSegura() {
        String configurada = System.getenv("PAPELERIA_COOKIE_SECURE");
        if (configurada != null && !configurada.isBlank()) {
            return Boolean.parseBoolean(configurada);
        }
        String origenes = System.getenv("PAPELERIA_FRONTEND_ORIGINS");
        return origenes != null && !origenes.isBlank();
    }

    private void salir(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (request.getSession(false) != null) request.getSession(false).invalidate();

        ok(response, Map.of("mensaje", "Sesión cerrada."));
    }

    @Override
    protected void doPatch(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            prepararPeticion(request, response);
            metodoNoPermitido(response, "PATCH");
        } catch (Exception ex) {
            manejarError(response, ex);
        }
    }

    @Override
    protected void doDelete(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            prepararPeticion(request, response);
            metodoNoPermitido(response, "DELETE");
        } catch (Exception ex) {
            manejarError(response, ex);
        }
    }

    @Override
    protected void doPut(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            prepararPeticion(request, response);
            metodoNoPermitido(response, "PUT");
        } catch (Exception ex) {
            manejarError(response, ex);
        }
    }

    /** PUSH reservado: este módulo no define eventos ni sincronización adicionales. */
    @Override
    protected void doPush(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            prepararPeticion(request, response);
            metodoNoPermitido(response, "PUSH");
        } catch (Exception ex) {
            manejarError(response, ex);
        }
    }
}
