package dao;

import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Consultas agregadas utilizadas por los reportes de ventas e insights de IA. */
public class ReportesDAO {

    public String nombreSucursal(int sucursal) throws SQLException {
        Map<String, Object> fila = Jdbc.uno("SELECT nombre FROM sucursales WHERE id_sucursal = ?", sucursal);
        return fila != null && fila.get("nombre") != null
                ? String.valueOf(fila.get("nombre"))
                : "Sucursal " + sucursal;
    }

    public Map<String, Object> resumenVentas(int sucursal, LocalDate desde, LocalDate hasta)
            throws SQLException {
        return Jdbc.uno("""
            WITH base_ventas AS (
                SELECT id_venta, total
                FROM ventas
                WHERE id_sucursal = ?
                  AND estado = 'Cobrado'
                  AND fecha_hora >= CAST(? AS DATE)
                  AND fecha_hora < CAST(? AS DATE) + 1
            ),
            rubro_prod AS (
                SELECT COALESCE(SUM(d.cantidad * d.precio_unitario), 0) AS ingreso,
                       COALESCE(SUM((d.precio_unitario - p.precio_compra) * d.cantidad), 0) AS utilidad
                FROM detalle_ventas_productos d
                INNER JOIN base_ventas v ON v.id_venta = d.id_venta
                INNER JOIN productos p ON p.id_producto = d.id_producto
            ),
            rubro_serv AS (
                SELECT COALESCE(SUM(CASE
                           WHEN LOWER(REPLACE(s.tipo_servicio, 'ó', 'o')) LIKE '%renta de computo%'
                           THEN 0 ELSE d.cantidad * d.precio_unitario END), 0) AS servicios,
                       COALESCE(SUM(CASE
                           WHEN LOWER(REPLACE(s.tipo_servicio, 'ó', 'o')) LIKE '%renta de computo%'
                           THEN d.cantidad * d.precio_unitario ELSE 0 END), 0) AS computo
                FROM detalle_ventas_servicios d
                INNER JOIN base_ventas v ON v.id_venta = d.id_venta
                INNER JOIN servicios_precios s ON s.id_servicio = d.id_servicio
            )
            SELECT COALESCE((SELECT SUM(total) FROM base_ventas), 0) AS "ingresoTotal",
                   (SELECT COUNT(*) FROM base_ventas) AS "ticketsCobrados",
                   COALESCE((SELECT AVG(total) FROM base_ventas), 0) AS "ticketPromedio",
                   COALESCE((SELECT MIN(total) FROM base_ventas), 0) AS "ticketMinimo",
                   COALESCE((SELECT MAX(total) FROM base_ventas), 0) AS "ticketMaximo",
                   (SELECT ingreso FROM rubro_prod) AS "ingresoProductos",
                   (SELECT utilidad FROM rubro_prod) AS "utilidadProductos",
                   (SELECT servicios FROM rubro_serv) AS "ingresoServicios",
                   (SELECT computo FROM rubro_serv) AS "ingresoRentaComputo"
            """, sucursal, desde, hasta);
    }

    public List<Map<String, Object>> desgloseMetodosPago(int sucursal, LocalDate desde, LocalDate hasta)
            throws SQLException {
        return Jdbc.consultar("""
            SELECT COALESCE(mp.nombre, 'Sin método') AS metodo,
                   COALESCE(mp.tipo, 'Otro') AS tipo,
                   COUNT(*) AS tickets,
                   COALESCE(SUM(v.total), 0) AS total
            FROM ventas v
            LEFT JOIN metodos_pago mp ON mp.id_metodo = v.id_metodo_pago
            WHERE v.id_sucursal = ?
              AND v.estado = 'Cobrado'
              AND v.fecha_hora >= CAST(? AS DATE)
              AND v.fecha_hora < CAST(? AS DATE) + 1
            GROUP BY COALESCE(mp.nombre, 'Sin método'), COALESCE(mp.tipo, 'Otro')
            ORDER BY total DESC, metodo
            """, sucursal, desde, hasta);
    }

    public List<Map<String, Object>> stockBajo(int sucursal) throws SQLException {
        return Jdbc.consultar("""
            SELECT p.id_producto AS "idProducto",
                   p.codigo_barras AS "codigoBarras",
                   p.nombre,
                   COALESCE(i.stock_actual, 0) AS "stockActual",
                   COALESCE(i.stock_minimo, 0) AS "stockMinimo",
                   GREATEST(0, COALESCE(i.stock_minimo, 0) - COALESCE(i.stock_actual, 0)) AS faltante
            FROM productos p
            LEFT JOIN inventario_sucursal i
                   ON i.id_producto = p.id_producto AND i.id_sucursal = ?
            WHERE p.activo = true
              AND COALESCE(i.stock_actual, 0) <= COALESCE(i.stock_minimo, 0)
            ORDER BY (COALESCE(i.stock_actual, 0) - COALESCE(i.stock_minimo, 0)) ASC, p.nombre ASC
            LIMIT 8
            """, sucursal);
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
