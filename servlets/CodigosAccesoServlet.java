package servlets;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import dao.RecuperacionDAO;
import extra.http.ApiException;
import extra.http.EntradaJson;
import jakarta.json.JsonObject;
import java.io.IOException;

/**
 * Estructura HTTP para la tabla public.codigos_acceso.
 * Endpoint público para solicitar un código y restablecer la contraseña.
 */
/** Tabla public.codigos_acceso; modelo correspondiente: {@link modelos.CodigoAcceso}. */
@WebServlet(name = "CodigosAccesoServlet", urlPatterns = "/api/codigos-acceso/*")
public class CodigosAccesoServlet extends JsonServlet {
    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            prepararPeticion(request, response);
            metodoNoPermitido(response, "GET");
        } catch (Exception ex) {
            manejarError(response, ex);
        }
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            prepararPeticion(request, response);
            String[] partes = segmentos(request);
            JsonObject body = leerObjeto(request);
            if (partes.length == 1 && "solicitar".equals(partes[0])) {
                RecuperacionDAO.solicitar(EntradaJson.texto(body, "username", 40).trim());
                ok(response, java.util.Map.of("mensaje", "Si la cuenta puede recuperarse, recibirás un código en el correo configurado."));
                return;
            }
            if (partes.length == 1 && "restablecer".equals(partes[0])) {
                String username = EntradaJson.texto(body, "username", 40).trim();
                String codigo = EntradaJson.texto(body, "codigo", 6).trim();
                if (!codigo.matches("\\d{6}")) throw new ApiException(400, "El código debe tener 6 dígitos.");
                String password = EntradaJson.texto(body, "nuevaContrasena", 200);
                if (password.length() < 8) throw new ApiException(400, "La nueva contraseña debe tener al menos 8 caracteres.");
                RecuperacionDAO.restablecer(username, codigo, password);
                ok(response, java.util.Map.of("mensaje", "Contraseña actualizada. Ya puedes iniciar sesión."));
                return;
            }
            metodoNoPermitido(response, "POST");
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
