package dao;

import extra.config.ConexionBD;
import extra.http.ApiException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Operaciones de renta de computadoras; conserva la tarifa histórica en renta_computo. */
public class RentaComputoDAO {
    private static final String PROYECCION = """
            SELECT r.id_renta AS "idRenta", r.id_equipo AS "idEquipo", r.id_venta AS "idVenta",
                   r.hora_inicio AS "horaInicio", r.hora_fin AS "horaFin",
                   r.tarifa_por_hora AS "tarifaPorHora", r.monto_calculado AS "montoCalculado",
                   r.estado_renta AS "estadoRenta", e.id_sucursal AS "idSucursal",
                   e.numero_equipo AS "numeroEquipo", e.descripcion, e.modelo,
                   FLOOR(EXTRACT(EPOCH FROM (CURRENT_TIMESTAMP - r.hora_inicio)) / 60)
                       AS "tiempoUsoMinutos",
                   CASE WHEN r.hora_fin IS NULL THEN NULL ELSE
                       GREATEST(0, FLOOR(EXTRACT(EPOCH FROM (r.hora_fin - CURRENT_TIMESTAMP)) / 60))
                   END AS "tiempoRestanteMinutos"
            FROM renta_computo r
            INNER JOIN equipos_computo e ON e.id_equipo = r.id_equipo
            """;

    public List<Map<String, Object>> activas(int sucursal) throws SQLException {
        return Jdbc.consultar(PROYECCION
                + " WHERE e.id_sucursal = ? AND r.estado_renta = 'En uso'"
                + " ORDER BY e.numero_equipo", sucursal);
    }

    public Map<String, Object> actualEquipo(int sucursal, int idEquipo) throws SQLException {
        return Jdbc.uno(PROYECCION
                + " WHERE e.id_sucursal = ? AND e.id_equipo = ? AND r.estado_renta = 'En uso'"
                + " ORDER BY r.hora_inicio DESC LIMIT 1", sucursal, idEquipo);
    }

    public Map<String, Object> porId(int sucursal, int idRenta) throws SQLException {
        return Jdbc.uno(PROYECCION + " WHERE e.id_sucursal = ? AND r.id_renta = ?",
                sucursal, idRenta);
    }

    /** Inicia una renta usando el precio vigente del servicio seleccionado. */
    public Map<String, Object> iniciar(int sucursal, int idEquipo, int idServicio, int minutos)
            throws SQLException {
        validarMinutos(minutos);
        try (Connection conexion = ConexionBD.obtenerConexion()) {
            boolean autoCommit = conexion.getAutoCommit();
            conexion.setAutoCommit(false);
            try {
                Map<String, Object> equipo = Jdbc.uno(conexion,
                        "SELECT estado_actual AS \"estadoActual\" FROM equipos_computo"
                                + " WHERE id_sucursal = ? AND id_equipo = ? FOR UPDATE",
                        sucursal, idEquipo);
                if (equipo == null) throw new ApiException(404, "No se encontró el equipo solicitado.");
                if ("Sin servicio".equals(equipo.get("estadoActual"))) {
                    throw new ApiException(409, "El equipo está fuera de servicio.");
                }
                Map<String, Object> activo = Jdbc.uno(conexion,
                        "SELECT id_renta FROM renta_computo"
                                + " WHERE id_equipo = ? AND estado_renta = 'En uso'"
                                + " ORDER BY hora_inicio DESC LIMIT 1 FOR UPDATE",
                        idEquipo);
                if (activo != null) throw new ApiException(409, "El equipo ya tiene una sesión activa.");

                Map<String, Object> servicio = Jdbc.uno(conexion,
                        "SELECT tipo_servicio AS \"tipoServicio\", precio_vigente AS \"precioVigente\""
                                + " FROM servicios_precios WHERE id_servicio = ? AND activo = TRUE",
                        idServicio);
                if (servicio == null) {
                    throw new ApiException(409, "El servicio seleccionado no existe o está inactivo.");
                }
                BigDecimal tarifa = (BigDecimal) servicio.get("precioVigente");
                if (tarifa == null || tarifa.signum() <= 0) {
                    throw new ApiException(409, "El servicio debe tener una tarifa mayor que cero.");
                }
                BigDecimal monto = tarifa.multiply(BigDecimal.valueOf(minutos))
                        .divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP);

                Map<String, Object> insertado = Jdbc.uno(conexion, """
                        INSERT INTO renta_computo
                            (id_equipo, hora_inicio, hora_fin, tarifa_por_hora, monto_calculado, estado_renta)
                        VALUES (?, CURRENT_TIMESTAMP,
                                CURRENT_TIMESTAMP + (? * INTERVAL '1 minute'), ?, ?, 'En uso')
                        RETURNING id_renta AS "idRenta"
                        """, idEquipo, minutos, tarifa, monto);
                Jdbc.ejecutar(conexion,
                        "UPDATE equipos_computo SET estado_actual = 'En uso'"
                                + " WHERE id_sucursal = ? AND id_equipo = ?", sucursal, idEquipo);
                conexion.commit();

                Map<String, Object> respuesta = new LinkedHashMap<>(
                        Jdbc.uno(conexion, PROYECCION + " WHERE r.id_renta = ?", insertado.get("idRenta")));
                respuesta.put("idServicio", idServicio);
                respuesta.put("tipoServicio", servicio.get("tipoServicio"));
                respuesta.put("precioServicio", tarifa);
                return respuesta;
            } catch (SQLException | RuntimeException error) {
                try {
                    conexion.rollback();
                } catch (SQLException rollback) {
                    error.addSuppressed(rollback);
                }
                throw error;
            } finally {
                conexion.setAutoCommit(autoCommit);
            }
        }
    }

    /** Extiende la hora programada y recalcula el importe con la tarifa guardada. */
    public Map<String, Object> ampliar(int sucursal, int idRenta, int minutos) throws SQLException {
        validarMinutos(minutos);
        try (Connection conexion = ConexionBD.obtenerConexion()) {
            Map<String, Object> actualizada = Jdbc.uno(conexion, """
                    WITH nuevo AS (
                        SELECT r.id_renta,
                               GREATEST(COALESCE(r.hora_fin, CURRENT_TIMESTAMP), CURRENT_TIMESTAMP)
                                   + (? * INTERVAL '1 minute') AS fin_nuevo
                        FROM renta_computo r
                        INNER JOIN equipos_computo e ON e.id_equipo = r.id_equipo
                        WHERE r.id_renta = ? AND e.id_sucursal = ? AND r.estado_renta = 'En uso'
                        FOR UPDATE OF r
                    )
                    UPDATE renta_computo r
                       SET hora_fin = n.fin_nuevo,
                           monto_calculado = ROUND((r.tarifa_por_hora
                               * EXTRACT(EPOCH FROM (n.fin_nuevo - r.hora_inicio)) / 3600)::numeric, 2)
                      FROM nuevo n
                     WHERE r.id_renta = n.id_renta
                    RETURNING r.id_renta
                    """, minutos, idRenta, sucursal);
            if (actualizada == null) {
                throw new ApiException(404, "No se encontró una sesión activa para ampliar.");
            }
            return porId(sucursal, idRenta);
        }
    }

    /** Finaliza la sesión, la deja pendiente de cobro y libera el equipo. */
    public Map<String, Object> terminar(int sucursal, int idRenta) throws SQLException {
        try (Connection conexion = ConexionBD.obtenerConexion()) {
            boolean autoCommit = conexion.getAutoCommit();
            conexion.setAutoCommit(false);
            try {
                Map<String, Object> terminada = Jdbc.uno(conexion, """
                        UPDATE renta_computo r
                           SET hora_fin = CASE WHEN r.hora_fin IS NULL OR r.hora_fin > CURRENT_TIMESTAMP
                                               THEN CURRENT_TIMESTAMP ELSE r.hora_fin END,
                               monto_calculado = ROUND((r.tarifa_por_hora * EXTRACT(EPOCH FROM
                                  ((CASE WHEN r.hora_fin IS NULL OR r.hora_fin > CURRENT_TIMESTAMP
                                         THEN CURRENT_TIMESTAMP ELSE r.hora_fin END) - r.hora_inicio)) / 3600)::numeric, 2),
                               estado_renta = 'Por cobrar'
                         FROM equipos_computo e
                        WHERE r.id_renta = ? AND e.id_equipo = r.id_equipo
                          AND e.id_sucursal = ? AND r.estado_renta = 'En uso'
                        RETURNING r.id_equipo AS "idEquipo"
                        """, idRenta, sucursal);
                if (terminada == null) {
                    throw new ApiException(404, "No se encontró una sesión activa para terminar.");
                }
                Jdbc.ejecutar(conexion,
                        "UPDATE equipos_computo SET estado_actual = 'Disponible'"
                                + " WHERE id_sucursal = ? AND id_equipo = ?",
                        sucursal, terminada.get("idEquipo"));
                conexion.commit();
                return porId(sucursal, idRenta);
            } catch (SQLException | RuntimeException error) {
                try {
                    conexion.rollback();
                } catch (SQLException rollback) {
                    error.addSuppressed(rollback);
                }
                throw error;
            } finally {
                conexion.setAutoCommit(autoCommit);
            }
        }
    }

    private static void validarMinutos(int minutos) {
        if (minutos < 1 || minutos > 24 * 60) {
            throw new ApiException(400, "El tiempo debe estar entre 1 minuto y 24 horas.");
        }
    }
}
