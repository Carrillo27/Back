package extra.servicio;

import dao.ProductoDAO;
import dao.VentaDAO;
import modelos.LineaTicket;
import modelos.LineaServicioTicket;
import modelos.Usuario;
import dao.Jdbc;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

public class VentaServicio {
    private static final BigDecimal TARIFA_COMPUTO = new BigDecimal("10.00");
    public record Detalle(int idProducto, int cantidad) {}

    public Map<String, Object> registrar(Usuario usuario, List<Detalle> detalles,
            BigDecimal recibido, BigDecimal totalEsperado) throws SQLException {
        return registrar(usuario, detalles, List.of(), 2, null, recibido, totalEsperado);
    }

    public Map<String, Object> registrar(Usuario usuario, List<Detalle> detalles,
            List<ServicioDetalle> servicios, BigDecimal recibido, BigDecimal totalEsperado) throws SQLException {
        return registrar(usuario, detalles, servicios, 2, null, recibido, totalEsperado);
    }

    public Map<String, Object> registrar(Usuario usuario, List<Detalle> detalles,
            List<ServicioDetalle> servicios, int idMetodoPago, String folioPago,
            BigDecimal recibido, BigDecimal totalEsperado) throws SQLException {
        return registrar(usuario, detalles, servicios, List.of(), idMetodoPago, folioPago, recibido, totalEsperado);
    }

    public Map<String, Object> registrar(Usuario usuario, List<Detalle> detalles,
            List<ServicioDetalle> servicios, List<Integer> idRentas, int idMetodoPago, String folioPago,
            BigDecimal recibido, BigDecimal totalEsperado) throws SQLException {
        if (detalles.size() + servicios.size() < 1 || detalles.size() + servicios.size() > 200) {
            throw new IllegalArgumentException("El ticket debe tener de 1 a 200 conceptos.");
        }
        var rentasUnicas = new HashSet<Integer>();
        if (idRentas != null) {
            for (Integer idRenta : idRentas) {
                if (idRenta == null || idRenta <= 0 || !rentasUnicas.add(idRenta)) {
                    throw new IllegalArgumentException("Revisa las sesiones de cómputo en el ticket.");
                }
            }
        }
        var ids = new HashSet<Integer>();
        var lineas = new ArrayList<LineaTicket>();
        var productos = new ProductoDAO().buscarProductos("", usuario.getIdSucursal());
        for (Detalle detalle : detalles) {
            if (detalle.cantidad() < 1 || !ids.add(detalle.idProducto())) {
                throw new IllegalArgumentException("Revisa las cantidades y los productos duplicados.");
            }
            var producto = productos.stream().filter(p -> p.getIdProducto() == detalle.idProducto())
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("Producto no disponible."));
            if (detalle.cantidad() > producto.getStockActual()) {
                throw new IllegalArgumentException("Existencias insuficientes para " + producto.getNombre());
            }
            var linea = new LineaTicket(producto);
            linea.setCantidad(detalle.cantidad());
            lineas.add(linea);
        }
        var lineasServicios = new ArrayList<LineaServicioTicket>();
        var serviciosRenta = new ArrayList<Boolean>();
        for (ServicioDetalle detalle : servicios) {
            if (detalle.idServicio() <= 0 || detalle.cantidad() == null
                    || detalle.cantidad().compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException("Revisa las cantidades de los servicios.");
            }
            Map<String, Object> servicio = Jdbc.uno("""
                    SELECT tipo_servicio AS "tipoServicio", precio_vigente AS "precioVigente", activo
                    FROM servicios_precios WHERE id_servicio = ?
                    """, detalle.idServicio());
            boolean renta = servicio != null && esRentaComputo((String) servicio.get("tipoServicio"));
            if (servicio == null || (!renta && Boolean.FALSE.equals(servicio.get("activo")))) {
                throw new IllegalArgumentException("Servicio no disponible.");
            }
            BigDecimal precio = renta
                    ? TARIFA_COMPUTO : (BigDecimal) servicio.get("precioVigente");
            lineasServicios.add(new LineaServicioTicket(detalle.idServicio(), detalle.cantidad(), precio));
            serviciosRenta.add(renta);
        }
        BigDecimal total = lineas.stream().map(LineaTicket::getSubtotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        for (int i = 0; i < lineasServicios.size(); i++) {
            BigDecimal importe = lineasServicios.get(i).precioUnitario()
                    .multiply(lineasServicios.get(i).cantidad());
            if (serviciosRenta.get(i)) importe = importe.setScale(0, RoundingMode.HALF_UP);
            total = total.add(importe);
        }
        if (total.compareTo(totalEsperado) != 0) {
            throw new IllegalArgumentException("El precio cambió. Actualiza el ticket antes de cobrar.");
        }
        int id = new VentaDAO().registrarVenta(usuario.getIdSucursal(), usuario.getIdUsuario(),
                idMetodoPago, total, recibido, folioPago, lineas, lineasServicios, idRentas);
        return Map.of("idVenta", id, "total", total, "recibido", recibido,
                "cambio", recibido.subtract(total), "mensaje", "Venta registrada correctamente.");
    }

    public record ServicioDetalle(int idServicio, BigDecimal cantidad) {}

    private static boolean esRentaComputo(String tipo) {
        return tipo != null && tipo.trim().toLowerCase(java.util.Locale.ROOT)
                .replace("ó", "o").equals("renta de computo");
    }
}
