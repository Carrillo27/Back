package servlets;

import dao.RentaComputoDAO;
import extra.http.EntradaJson;
import extra.http.Respuestas;
import extra.http.SesionServlet;
import jakarta.json.JsonObject;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;

/** Tabla public.renta_computo; modelo correspondiente: {@link modelos.RentaComputo}. */
@WebServlet(name = "RentaComputoServlet", urlPatterns = "/api/renta-computo/*")
public class RentaComputoServlet extends JsonServlet {
    private final RentaComputoDAO dao = new RentaComputoDAO();

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            prepararPeticion(request, response);
            String[] ruta = segmentos(request);
            int sucursal = SesionServlet.usuario(request).getIdSucursal();
            if (ruta.length == 0) {
                ok(response, dao.activas(sucursal));
            } else if (ruta.length == 2 && "equipo".equals(ruta[0])) {
                Map<String, Object> actual = dao.actualEquipo(sucursal, id(ruta[1]));
                ok(response, actual == null ? Map.of("activo", false) : actual);
            } else if (ruta.length == 1) {
                ok(response, Respuestas.existente(dao.porId(sucursal, id(ruta[0]))));
            } else {
                json(response, 404, Map.of("mensaje", "La ruta solicitada no existe."));
            }
        } catch (Exception ex) {
            manejarError(response, ex);
        }
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            prepararPeticion(request, response);
            if (segmentos(request).length != 0) {
                json(response, 404, Map.of("mensaje", "La ruta solicitada no existe."));
                return;
            }
            JsonObject body = leerObjeto(request);
            ok(response, dao.iniciar(SesionServlet.usuario(request).getIdSucursal(),
                    EntradaJson.entero(body, "idEquipo"), EntradaJson.entero(body, "idServicio"),
                    EntradaJson.entero(body, "minutos")));
        } catch (Exception ex) {
            manejarError(response, ex);
        }
    }

    @Override
    protected void doPut(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            prepararPeticion(request, response);
            String[] ruta = segmentos(request);
            if (ruta.length != 2) {
                json(response, 404, Map.of("mensaje", "La ruta solicitada no existe."));
                return;
            }
            JsonObject body = leerObjeto(request);
            int sucursal = SesionServlet.usuario(request).getIdSucursal();
            int idRenta = id(ruta[0]);
            if ("tiempo".equals(ruta[1])) {
                ok(response, dao.ampliar(sucursal, idRenta, EntradaJson.entero(body, "minutos")));
            } else if ("terminar".equals(ruta[1])) {
                ok(response, dao.terminar(sucursal, idRenta));
            } else {
                json(response, 404, Map.of("mensaje", "La ruta solicitada no existe."));
            }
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
