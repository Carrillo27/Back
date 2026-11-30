package extra.validacion;

import modelos.LineaTicket;
import modelos.LineaServicioTicket;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Reglas del ticket antes de iniciar la transacción de venta. */
public final class ValidacionVenta {
    private ValidacionVenta() { }

    public static BigDecimal validar(int idSucursal, int idUsuario, int idMetodoPago,
            BigDecimal total, BigDecimal montoRecibido, List<LineaTicket> lineas)
            throws SQLException {
        return validar(idSucursal, idUsuario, idMetodoPago, total, montoRecibido, lineas, List.of());
    }

    public static BigDecimal validar(int idSucursal, int idUsuario, int idMetodoPago,
            BigDecimal total, BigDecimal montoRecibido, List<LineaTicket> lineas,
            List<LineaServicioTicket> servicios) throws SQLException {
        if (idSucursal <= 0 || idUsuario <= 0) {
            throw new SQLException("El usuario o la sucursal no son válidos.");
        }
        if (idMetodoPago <= 0) {
            throw new SQLException("El método de pago no es válido.");
        }
        if ((lineas == null || lineas.isEmpty()) && (servicios == null || servicios.isEmpty())) {
            throw new SQLException("No se puede registrar una venta sin conceptos.");
        }

        BigDecimal totalCalculado = BigDecimal.ZERO;
        Set<Integer> productosRegistrados = new HashSet<>();

        for (LineaTicket linea : lineas) {
            if (linea == null) {
                throw new SQLException("El ticket contiene una línea inválida.");
            }
            if (linea.getIdProducto() <= 0) {
                throw new SQLException("El ticket contiene un producto inválido.");
            }
            if (!productosRegistrados.add(
                    linea.getIdProducto())) {
                throw new SQLException("El ticket contiene productos duplicados.");
            }
            if (linea.getCantidad() <= 0) {
                throw new SQLException(
                        "Cantidad inválida para: "
                        + linea.getNombre()
                );
            }

            BigDecimal precio = linea.getPrecioUnitario();
            if (precio == null
                    || precio.compareTo(BigDecimal.ZERO) < 0
                    || precio.scale() > 2) {
                throw new SQLException(
                        "Precio inválido para: "
                        + linea.getNombre()
                );
            }
            totalCalculado = totalCalculado.add(
                    precio.multiply(
                            BigDecimal.valueOf(
                                    linea.getCantidad()
                            )
                    )
            );
        }
        for (LineaServicioTicket servicio : servicios == null ? List.<LineaServicioTicket>of() : servicios) {
            if (servicio == null || servicio.idServicio() <= 0
                    ) {
                throw new SQLException("El ticket contiene un servicio inválido.");
            }
            if (servicio.cantidad() == null || servicio.cantidad().compareTo(BigDecimal.ZERO) <= 0
                    || servicio.cantidad().scale() > 4) {
                throw new SQLException("La cantidad del servicio no es válida.");
            }
            BigDecimal precio = servicio.precioUnitario();
            if (precio == null || precio.compareTo(BigDecimal.ZERO) < 0 || precio.scale() > 2) {
                throw new SQLException("El precio del servicio no es válido.");
            }
            totalCalculado = totalCalculado.add(precio.multiply(servicio.cantidad()));
        }
        if (total == null
                || total.compareTo(BigDecimal.ZERO) <= 0) {
            throw new SQLException("El total de la venta debe ser mayor que cero.");
        }
        if (total.compareTo(totalCalculado) != 0) {
            throw new SQLException("El total de la venta no coincide con el ticket.");
        }
        if (total.scale() > 2) {
            throw new SQLException("El total debe tener máximo dos decimales.");
        }
        if (montoRecibido == null) {
            throw new SQLException("Debes ingresar el dinero recibido.");
        }
        if (montoRecibido.compareTo(BigDecimal.ZERO) < 0) {
            throw new SQLException("El dinero recibido no puede ser negativo.");
        }
        if (montoRecibido.scale() > 2) {
            throw new SQLException("El importe recibido debe tener máximo dos decimales.");
        }
        if (montoRecibido.compareTo(totalCalculado) < 0) {
            throw new SQLException("El dinero recibido es insuficiente.");
        }
        return totalCalculado;
    }
}
