package modelos;

import java.math.BigDecimal;

/** Línea de un servicio que se cobra dentro del ticket. */
public record LineaServicioTicket(
        int idServicio,
        BigDecimal cantidad,
        BigDecimal precioUnitario
) {
}
