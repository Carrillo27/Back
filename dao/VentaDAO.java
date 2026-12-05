package dao;

import extra.config.ConexionBD;
import modelos.LineaTicket;
import modelos.LineaServicioTicket;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import extra.validacion.ValidacionVenta;
import java.util.List;

public class VentaDAO {

    public VentaDAO() {
    }
    // 1. REGISTRAR VENTA COMPLETA
    public int registrarVenta(
            int idSucursal,
            int idUsuario,
            int idMetodoPago,
            BigDecimal total,
            BigDecimal montoRecibido,
            List<LineaTicket> lineas
    ) throws SQLException {

        return registrarVenta(idSucursal, idUsuario, idMetodoPago, total, montoRecibido, lineas, List.of());
    }

    public int registrarVenta(
            int idSucursal,
            int idUsuario,
            int idMetodoPago,
            BigDecimal total,
            BigDecimal montoRecibido,
            List<LineaTicket> lineas,
            List<LineaServicioTicket> servicios
    ) throws SQLException {
        return registrarVenta(idSucursal, idUsuario, idMetodoPago, total, montoRecibido, null,
                lineas, servicios);
    }

    public int registrarVenta(
            int idSucursal,
            int idUsuario,
            int idMetodoPago,
            BigDecimal total,
            BigDecimal montoRecibido,
            String folioPago,
            List<LineaTicket> lineas,
            List<LineaServicioTicket> servicios
    ) throws SQLException {
        return registrarVenta(idSucursal, idUsuario, idMetodoPago, total, montoRecibido, folioPago,
                lineas, servicios, List.of());
    }

    public int registrarVenta(
            int idSucursal,
            int idUsuario,
            int idMetodoPago,
            BigDecimal total,
            BigDecimal montoRecibido,
            String folioPago,
            List<LineaTicket> lineas,
            List<LineaServicioTicket> servicios,
            List<Integer> idRentas
    ) throws SQLException {

        BigDecimal totalCalculado = ValidacionVenta.validar(
                idSucursal, idUsuario, idMetodoPago, total, montoRecibido, lineas, servicios);

        // Todas las operaciones utilizan
        // la misma conexión y transacción.
        try (Connection conexion =
                ConexionBD.obtenerConexion()) {

            conexion.setAutoCommit(false);
            try {

                // 1. Validar método, disponibilidad y folio de pago.
                boolean efectivo = validarMetodoPago(
                        conexion,
                        idMetodoPago,
                        folioPago
                );

                // 2. Obtener y bloquear la caja abierta.
                int idTurnoCaja = bloquearCajaAbierta(
                        conexion,
                        idSucursal,
                        idUsuario
                );

                validarPrecios(conexion, lineas);
                validarPreciosServicios(conexion, servicios);

                // 3. Descontar inventario.
                descontarInventario(
                        conexion,
                        idSucursal,
                        lineas
                );

                // 4. Registrar el encabezado
                // asociado al turno de caja.
                int idVenta = insertarEncabezado(
                        conexion,
                        idSucursal,
                        idUsuario,
                        idMetodoPago,
                        idTurnoCaja,
                        totalCalculado,
                        montoRecibido,
                        folioPago
                );

                // 5. Registrar los detalles.
                insertarDetalles(
                        conexion,
                        idVenta,
                        lineas,
                        servicios
                );

                // 6. Registrar salidas de inventario.
                registrarMovimientosInventario(
                        conexion,
                        idVenta,
                        idSucursal,
                        idUsuario,
                        lineas
                );

                // 7. Solo el efectivo aumenta el dinero físico esperado en caja.
                if (efectivo) {
                    registrarIngresoCaja(
                            conexion,
                            idTurnoCaja,
                            idUsuario,
                            idVenta,
                            totalCalculado
                    );
                }

                // 8. Vincular las sesiones de cómputo cobradas en este ticket.
                marcarRentasCobradas(conexion, idSucursal, idVenta, idRentas);

                // 9. Confirmar toda la operación.
                conexion.commit();
                return idVenta;
            } catch (SQLException | RuntimeException e) {
                try {
                    conexion.rollback();
                } catch (SQLException rollbackError) {
                    e.addSuppressed(rollbackError);
                }
                throw e;
            }
        }
    }
    private void validarPrecios(Connection conexion, List<LineaTicket> lineas) throws SQLException {
        String sql = """
            SELECT p.precio_venta FROM productos p
            JOIN categorias c ON c.id_categoria = p.id_categoria
            WHERE p.id_producto = ? AND p.activo AND c.activa
            FOR SHARE OF p, c
            """;
        try (PreparedStatement ps = conexion.prepareStatement(sql)) {
            for (LineaTicket linea : lineas) {
                ps.setInt(1, linea.getIdProducto());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next() || rs.getBigDecimal(1).compareTo(linea.getPrecioUnitario()) != 0) {
                        throw new SQLException("El producto o su precio cambió. Actualiza el ticket.");
                    }
                }
            }
        }
    }

    private void validarPreciosServicios(Connection conexion, List<LineaServicioTicket> servicios)
            throws SQLException {
        String sql = """
            SELECT tipo_servicio, precio_vigente, activo FROM servicios_precios
            WHERE id_servicio = ?
            FOR SHARE
            """;
        try (PreparedStatement ps = conexion.prepareStatement(sql)) {
            for (LineaServicioTicket servicio : servicios) {
                ps.setInt(1, servicio.idServicio());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new SQLException("El servicio o su precio cambió. Actualiza el ticket.");
                    }
                    BigDecimal precioServidor = esRentaComputo(rs.getString(1))
                            ? new BigDecimal("10.00") : rs.getBigDecimal(2);
                    if (!esRentaComputo(rs.getString(1)) && !rs.getBoolean(3)) {
                        throw new SQLException("El servicio o su precio cambió. Actualiza el ticket.");
                    }
                    if (precioServidor.compareTo(servicio.precioUnitario()) != 0) {
                        throw new SQLException("El servicio o su precio cambió. Actualiza el ticket.");
                    }
                }
            }
        }
    }

    private static boolean esRentaComputo(String tipo) {
        return tipo != null && tipo.trim().toLowerCase(java.util.Locale.ROOT)
                .replace("ó", "o").equals("renta de computo");
    }
    // 2. VALIDAR METODO DE PAGO
    private boolean validarMetodoPago(
            Connection conexion,
            int idMetodoPago,
            String folioPago
    ) throws SQLException {

        String sql = """
            SELECT tipo, requiere_folio
            FROM metodos_pago
            WHERE id_metodo = ?
              AND activo = TRUE
            """;
        try (PreparedStatement ps =
                conexion.prepareStatement(sql)) {
            ps.setInt(1, idMetodoPago);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException("El método de pago no está disponible.");
                }
                String tipo = rs.getString("tipo");
                boolean requiereFolio = rs.getBoolean("requiere_folio");
                if (requiereFolio && (folioPago == null || folioPago.isBlank())) {
                    throw new SQLException("Ingresa el folio o referencia del pago.");
                }
                return "Efectivo".equalsIgnoreCase(tipo);
            }
        }
    }
    // 3. BLOQUEAR CAJA ABIERTA
    private int bloquearCajaAbierta(
            Connection conexion,
            int idSucursal,
            int idUsuario
    ) throws SQLException {

        String sql = """
            SELECT t.id_turno_caja
            FROM turnos_caja t
            INNER JOIN usuarios u
                ON u.id_sucursal = t.id_sucursal
            WHERE t.id_sucursal = ?
              AND t.estado = 'Abierta'
              AND u.id_usuario = ?
              AND u.activo = TRUE
            FOR UPDATE OF t
            """;
        try (PreparedStatement ps =
                conexion.prepareStatement(sql)) {
            ps.setInt(1, idSucursal);
            ps.setInt(2, idUsuario);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt("id_turno_caja");
                }
                throw new SQLException(
                        "No hay una caja abierta para "
                        + "esta sucursal o el usuario "
                        + "no está autorizado."
                );
            }
        }
    }
    // 4. INSERTAR ENCABEZADO
    private int insertarEncabezado(
            Connection conexion,
            int idSucursal,
            int idUsuario,
            int idMetodoPago,
            int idTurnoCaja,
            BigDecimal total,
            BigDecimal montoRecibido,
            String folioPago
    ) throws SQLException {

        String sql = """
            INSERT INTO ventas (
                id_sucursal,
                id_usuario,
                id_metodo_pago,
                id_turno_caja,
                porcentaje_impuesto,
                subtotal,
                total,
                monto_recibido,
                folio_pago,
                estado
            )
            VALUES (?, ?, ?, ?, 0, ?, ?, ?, ?, 'Cobrado')
            RETURNING id_venta
            """;
        try (PreparedStatement ps =
                conexion.prepareStatement(sql)) {
            ps.setInt(1, idSucursal);
            ps.setInt(2, idUsuario);
            ps.setInt(3, idMetodoPago);
            ps.setInt(4, idTurnoCaja);
            ps.setBigDecimal(5, total);
            ps.setBigDecimal(6, total);
            ps.setBigDecimal(7, montoRecibido);
            ps.setString(8, folioPago);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt("id_venta");
                }
                throw new SQLException("No se pudo obtener el ID de la venta.");
            }
        }
    }
    // 5. INSERTAR DETALLES
    private void insertarDetalles(
            Connection conexion,
            int idVenta,
            List<LineaTicket> lineas,
            List<LineaServicioTicket> servicios
    ) throws SQLException {

        String sql = """
            INSERT INTO detalle_ventas_productos (
                id_venta,
                id_producto,
                cantidad,
                precio_unitario
            )
            VALUES (?, ?, ?, ?)
            """;
        try (PreparedStatement ps =
                conexion.prepareStatement(sql)) {

            for (LineaTicket linea : lineas) {
                ps.setInt(1, idVenta);
                ps.setInt(2, linea.getIdProducto());
                ps.setInt(3, linea.getCantidad());
                ps.setBigDecimal(
                        4,
                        linea.getPrecioUnitario()
                );
                ps.addBatch();
            }
            ps.executeBatch();
        }
        if (servicios.isEmpty()) return;
        String sqlServicios = """
            INSERT INTO detalle_ventas_servicios (
                id_venta, id_servicio, cantidad, precio_unitario
            ) VALUES (?, ?, ?, ?)
            """;
        try (PreparedStatement ps = conexion.prepareStatement(sqlServicios)) {
            for (LineaServicioTicket servicio : servicios) {
                ps.setInt(1, idVenta);
                ps.setInt(2, servicio.idServicio());
                ps.setBigDecimal(3, servicio.cantidad());
                ps.setBigDecimal(4, servicio.precioUnitario());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }
    // 6. DESCONTAR INVENTARIO
    private void descontarInventario(
            Connection conexion,
            int idSucursal,
            List<LineaTicket> lineas
    ) throws SQLException {

        String sql = """
            UPDATE inventario_sucursal
            SET stock_actual = stock_actual - ?
            WHERE id_sucursal = ?
              AND id_producto = ?
              AND stock_actual >= ?
            """;
        try (PreparedStatement ps =
                conexion.prepareStatement(sql)) {

            for (LineaTicket linea : lineas) {

                int cantidad = linea.getCantidad();
                ps.setInt(1, cantidad);
                ps.setInt(2, idSucursal);
                ps.setInt(3, linea.getIdProducto());
                ps.setInt(4, cantidad);

                int filasActualizadas =
                        ps.executeUpdate();
                if (filasActualizadas != 1) {
                    throw new SQLException(
                            "No hay existencias suficientes para: "
                            + linea.getNombre()
                    );
                }
            }
        }
    }
    // 7. REGISTRAR MOVIMIENTOS DE INVENTARIO
    private void registrarMovimientosInventario(
            Connection conexion,
            int idVenta,
            int idSucursal,
            int idUsuario,
            List<LineaTicket> lineas
    ) throws SQLException {

        String sql = """
            INSERT INTO movimientos_inventario (
                id_sucursal,
                id_producto,
                id_usuario,
                id_tipo_movimiento,
                origen_movimiento,
                cantidad_afectada
            )
            VALUES (?, ?, ?, ?, ?, ?)
            """;
        try (PreparedStatement ps =
                conexion.prepareStatement(sql)) {

            for (LineaTicket linea : lineas) {
                ps.setInt(1, idSucursal);
                ps.setInt(2, linea.getIdProducto());
                ps.setInt(3, idUsuario);

                // Tipo 1: salida por venta.
                ps.setInt(4, 1);
                ps.setString(
                        5,
                        "VENTA-" + idVenta
                );
                ps.setInt(
                        6,
                        linea.getCantidad()
                );
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }
    // 8. REGISTRAR INGRESO EN CAJA
    private void registrarIngresoCaja(
            Connection conexion,
            int idTurnoCaja,
            int idUsuario,
            int idVenta,
            BigDecimal totalVenta
    ) throws SQLException {

        String sql = """
            INSERT INTO movimientos_caja (
                id_turno_caja,
                id_usuario,
                id_venta,
                tipo,
                monto,
                concepto
            )
            VALUES (?, ?, ?, 'VENTA', ?, ?)
            """;
        try (PreparedStatement ps =
                conexion.prepareStatement(sql)) {
            ps.setInt(1, idTurnoCaja);
            ps.setInt(2, idUsuario);
            ps.setInt(3, idVenta);
            ps.setBigDecimal(4, totalVenta);
            ps.setString(
                    5,
                    "Ingreso por venta " + idVenta
            );

            int filasInsertadas = ps.executeUpdate();
            if (filasInsertadas != 1) {
                throw new SQLException(
                        "No se pudo registrar "
                        + "el ingreso de la venta en caja."
                );
            }
        }
    }

    private void marcarRentasCobradas(Connection conexion, int idSucursal, int idVenta, List<Integer> idRentas)
            throws SQLException {
        if (idRentas == null || idRentas.isEmpty()) return;
        String sql = """
                UPDATE renta_computo r
                   SET id_venta = ?,
                       estado_renta = CASE
                           WHEN r.estado_renta = 'En uso'
                            AND (r.hora_fin IS NULL OR r.hora_fin > CURRENT_TIMESTAMP)
                           THEN 'En uso'
                           ELSE 'Cobrada'
                       END
                 FROM equipos_computo e
                WHERE r.id_renta = ?
                  AND e.id_equipo = r.id_equipo
                  AND e.id_sucursal = ?
                  AND r.id_venta IS NULL
                  AND r.estado_renta IN ('En uso', 'Por cobrar')
                RETURNING r.id_equipo AS "idEquipo"
                """;
        try (PreparedStatement ps = conexion.prepareStatement(sql)) {
            for (Integer idRenta : idRentas) {
                if (idRenta == null || idRenta <= 0) {
                    throw new SQLException("La sesión de cómputo no es válida.");
                }
                ps.setInt(1, idVenta);
                ps.setInt(2, idRenta);
                ps.setInt(3, idSucursal);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new SQLException("La sesión de cómputo ya fue cobrada o no está disponible.");
                    }
                }
            }
        }
        String liberar = """
                UPDATE equipos_computo e
                   SET estado_actual = 'Disponible'
                 WHERE e.id_sucursal = ?
                   AND e.estado_actual = 'En uso'
                   AND NOT EXISTS (
                       SELECT 1 FROM renta_computo r
                        WHERE r.id_equipo = e.id_equipo AND r.estado_renta = 'En uso'
                   )
                """;
        try (PreparedStatement ps = conexion.prepareStatement(liberar)) {
            ps.setInt(1, idSucursal);
            ps.executeUpdate();
        }
    }
}
