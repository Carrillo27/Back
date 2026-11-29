package dao;

import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Consultas agregadas utilizadas por los reportes de ventas. */
public class ReportesDAO {

    public Map<String, Object> resumenVentas(int sucursal, LocalDate desde, LocalDate hasta)
            throws SQLException {
        return Jdbc.uno("""
            SELECT COALESCE(SUM(CASE WHEN estado = 'Cobrado' THEN total ELSE 0 END), 0)
                       AS "ingresoTotal",
                   COUNT(*) FILTER (WHERE estado = 'Cobrado') AS "ticketsCobrados",
                   COALESCE(AVG(total) FILTER (WHERE estado = 'Cobrado'), 0)
                       AS "ticketPromedio"
            FROM ventas
            WHERE id_sucursal = ?
              AND fecha_hora >= CAST(? AS DATE)
              AND fecha_hora < CAST(? AS DATE) + 1
            """, sucursal, desde, hasta);
    }

    /**
     * Agrupa productos y servicios cobrados en el periodo. El frontend muestra
     * hasta los diez primeros registros para dibujar el análisis.
     */
    public List<Map<String, Object>> productosMasVendidos(int sucursal, LocalDate desde, LocalDate hasta)
            throws SQLException {
        return Jdbc.consultar("""
            SELECT nombre, SUM(cantidad) AS cantidad, SUM(importe) AS importe
            FROM (
                SELECT p.nombre AS nombre, d.cantidad::numeric AS cantidad,
                       (d.cantidad * d.precio_unitario)::numeric AS importe
                FROM detalle_ventas_productos d
                INNER JOIN ventas v ON v.id_venta = d.id_venta
                INNER JOIN productos p ON p.id_producto = d.id_producto
                WHERE v.id_sucursal = ? AND v.estado = 'Cobrado'
                  AND v.fecha_hora >= CAST(? AS DATE)
                  AND v.fecha_hora < CAST(? AS DATE) + 1
                UNION ALL
                SELECT TRIM(CONCAT_WS(' ', s.tipo_servicio,
                                      NULLIF(s.color, ''),
                                      NULLIF(s.tamano, ''),
                                      CASE WHEN s.doble_cara THEN 'doble cara' END)) AS nombre,
                       d.cantidad::numeric AS cantidad,
                       (d.cantidad * d.precio_unitario)::numeric AS importe
                FROM detalle_ventas_servicios d
                INNER JOIN ventas v ON v.id_venta = d.id_venta
                INNER JOIN servicios_precios s ON s.id_servicio = d.id_servicio
                WHERE v.id_sucursal = ? AND v.estado = 'Cobrado'
                  AND v.fecha_hora >= CAST(? AS DATE)
                  AND v.fecha_hora < CAST(? AS DATE) + 1
            ) vendidos
            GROUP BY nombre
            ORDER BY SUM(cantidad) DESC, nombre
            LIMIT 10
            """, sucursal, desde, hasta, sucursal, desde, hasta);
    }
}
