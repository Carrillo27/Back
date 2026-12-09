package servlets;

import dao.HistorialVentasDAO;
import dao.ReportesDAO;
import extra.http.ApiException;
import extra.http.SesionServlet;
import extra.servicio.AnalisisReportesIA;
import modelos.Usuario;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reportes agregados que alimentan la vista de Reportes del frontend. */
@WebServlet(name = "ReportesServlet", urlPatterns = "/api/reportes/*")
public class ReportesServlet extends JsonServlet {
    private final ReportesDAO dao = new ReportesDAO();

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            prepararPeticion(request, response);
            String[] ruta = segmentos(request);
            boolean esVentas = ruta.length == 1 && "ventas".equals(ruta[0]);
            boolean esAnalisis = ruta.length == 1 && "analisis".equals(ruta[0]);
            if (!esVentas && !esAnalisis) {
                json(response, HttpServletResponse.SC_NOT_FOUND,
                        Map.of("mensaje", "La ruta solicitada no existe."));
                return;
            }
            Usuario usuario = SesionServlet.usuario(request);
            LocalDate fin = fecha(request.getParameter("hasta"), LocalDate.now(), "hasta");
            LocalDate inicio = fecha(request.getParameter("desde"), fin.withDayOfMonth(1), "desde");
            if (inicio.isAfter(fin)) {
                throw new ApiException(400, "La fecha inicial no puede ser posterior a la final.");
            }
            if (inicio.plusYears(1).isBefore(fin)) {
                throw new ApiException(400, "El rango máximo es de un año.");
            }

            int sucursal = usuario.getIdSucursal();
            String nombreSucursal = dao.nombreSucursal(sucursal);
            Map<String, Object> resumen = dao.resumenVentas(sucursal, inicio, fin);
            List<Map<String, Object>> metodosPago = dao.desgloseMetodosPago(sucursal, inicio, fin);
            List<Map<String, Object>> masVendidos = dao.productosMasVendidos(sucursal, inicio, fin);
            List<Map<String, Object>> stockBajo = dao.stockBajo(sucursal);

            if (esAnalisis) {
                ok(response, AnalisisReportesIA.generar(
                        nombreSucursal, inicio, fin, resumen, metodosPago, masVendidos, stockBajo));
                return;
            }

            Map<String, Object> respuesta = new LinkedHashMap<>();
            respuesta.put("sucursal", nombreSucursal);
            respuesta.put("desde", inicio.toString());
            respuesta.put("hasta", fin.toString());
            respuesta.put("resumen", resumen);
            respuesta.put("metodosPago", metodosPago);
            respuesta.put("productosMasVendidos", masVendidos);
            respuesta.put("stockBajo", stockBajo);
            respuesta.put("ventas", new HistorialVentasDAO().listar(sucursal, inicio, fin, null));
            ok(response, respuesta);
        } catch (Exception ex) {
            manejarError(response, ex);
        }
    }

    private static LocalDate fecha(String texto, LocalDate predeterminada, String campo) {
        try {
            return texto == null || texto.isBlank() ? predeterminada : LocalDate.parse(texto);
        } catch (DateTimeParseException ex) {
            throw new ApiException(400, "La fecha " + campo + " debe tener el formato AAAA-MM-DD.");
        }
    }

    @Override protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try { prepararPeticion(request, response); metodoNoPermitido(response, "POST"); }
        catch (Exception ex) { manejarError(response, ex); }
    }
    @Override protected void doPut(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try { prepararPeticion(request, response); metodoNoPermitido(response, "PUT"); }
        catch (Exception ex) { manejarError(response, ex); }
    }
    @Override protected void doDelete(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try { prepararPeticion(request, response); metodoNoPermitido(response, "DELETE"); }
        catch (Exception ex) { manejarError(response, ex); }
    }
    @Override protected void doPatch(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try { prepararPeticion(request, response); metodoNoPermitido(response, "PATCH"); }
        catch (Exception ex) { manejarError(response, ex); }
    }
}
