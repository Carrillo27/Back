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
    private static final BigDecimal TARIFA_COMPUTO = new BigDecimal("10.00");
    private static final String PROYECCION = """
            SELECT r.id_renta AS "idRenta", r.id_equipo AS "idEquipo", r.id_venta AS "idVenta",
                   r.hora_inicio AS "horaInicio", r.hora_fin AS "horaFin",
                   r.tarifa_por_hora AS "tarifaPorHora", r.monto_calculado AS "montoCalculado",
                   r.estado_renta AS "estadoRenta", (r.id_venta IS NOT NULL) AS pagada,
                   e.id_sucursal AS "idSucursal",
                   e.numero_equipo AS "numeroEquipo", e.descripcion, e.modelo,
                   FLOOR(EXTRACT(EPOCH FROM (CURRENT_TIMESTAMP - r.hora_inicio)) / 60)
                       AS "tiempoUsoMinutos",
                   CASE WHEN r.hora_fin IS NULL THEN NULL ELSE
                       GREATEST(0, FLOOR(EXTRACT(EPOCH FROM (r.hora_fin - CURRENT_TIMESTAMP)) / 60))
                   END AS "tiempoRestanteMinutos"
            FROM renta_computo r
            INNER JOIN equipos_computo e ON e.id_equipo = r.id_equipo
            """;

    /** Libera automáticamente las rentas cuyo tiempo ya venció. */
    public static void liberarVencidas(Connection conexion, int sucursal) throws SQLException {
        Jdbc.ejecutar(conexion, """
                UPDATE renta_computo r
                   SET estado_renta = CASE WHEN r.id_venta IS NOT NULL THEN 'Cobrada' ELSE 'Por cobrar' END
                  FROM equipos_computo e
                 WHERE r.id_equipo = e.id_equipo
                   AND e.id_sucursal = ?
                   AND r.estado_renta = 'En uso'
                   AND r.hora_fin IS NOT NULL
                   AND r.hora_fin <= CURRENT_TIMESTAMP
                """, sucursal);
        Jdbc.ejecutar(conexion, """
                UPDATE equipos_computo e
                   SET estado_actual = 'Disponible'
                 WHERE e.id_sucursal = ?
                   AND e.estado_actual = 'En uso'
                   AND NOT EXISTS (
                       SELECT 1 FROM renta_computo r
                        WHERE r.id_equipo = e.id_equipo AND r.estado_renta = 'En uso'
                   )
                """, sucursal);
    }

    public List<Map<String, Object>> activas(int sucursal) throws SQLException {
        try (Connection conexion = ConexionBD.obtenerConexion()) {
            liberarVencidas(conexion, sucursal);
            return Jdbc.consultar(conexion, PROYECCION
                    + " WHERE e.id_sucursal = ? AND r.estado_renta = 'En uso'"
                    + " ORDER BY e.numero_equipo", sucursal);
        }
    }

    public Map<String, Object> actualEquipo(int sucursal, int idEquipo) throws SQLException {
        try (Connection conexion = ConexionBD.obtenerConexion()) {
            liberarVencidas(conexion, sucursal);
            return Jdbc.uno(conexion, PROYECCION
                    + " WHERE e.id_sucursal = ? AND e.id_equipo = ? AND r.estado_renta = 'En uso'"
                    + " ORDER BY r.hora_inicio DESC LIMIT 1", sucursal, idEquipo);
        }
    }

    public Map<String, Object> porId(int sucursal, int idRenta) throws SQLException {
        return Jdbc.uno(PROYECCION + " WHERE e.id_sucursal = ? AND r.id_renta = ?",
                sucursal, idRenta);
    }

    /** Inicia una renta con la tarifa fija de computadoras; el servicio solo identifica la línea histórica. */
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
                                + " FROM servicios_precios WHERE id_servicio = ?",
                        idServicio);
                if (servicio == null || !esRentaComputo((String) servicio.get("tipoServicio"))) {
                    throw new ApiException(409, "No está configurada la tarifa interna de renta de computadoras.");
                }
                BigDecimal tarifa = TARIFA_COMPUTO;
                BigDecimal monto = tarifa.multiply(BigDecimal.valueOf(minutos))
                        .divide(BigDecimal.valueOf(60), 0, RoundingMode.HALF_UP);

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

    /**
     * Extiende la hora programada; si la sesión inicial ya fue cobrada, la cierra como 'Cobrada'
     * y abre una nueva sesión por los minutos adicionales para cobrarlos por separado.
     */
    public Map<String, Object> ampliar(int sucursal, int idRenta, int minutos) throws SQLException {
        validarMinutos(minutos);
        try (Connection conexion = ConexionBD.obtenerConexion()) {
            boolean autoCommit = conexion.getAutoCommit();
            conexion.setAutoCommit(false);
            try {
                Map<String, Object> actual = Jdbc.uno(conexion, """
                        SELECT r.id_equipo AS "idEquipo", r.id_venta AS "idVenta",
                               r.tarifa_por_hora AS "tarifaPorHora"
                          FROM renta_computo r
                         INNER JOIN equipos_computo e ON e.id_equipo = r.id_equipo
                         WHERE r.id_renta = ? AND e.id_sucursal = ? AND r.estado_renta = 'En uso'
                         FOR UPDATE OF r
                        """, idRenta, sucursal);
                if (actual == null) {
                    throw new ApiException(404, "No se encontró una sesión activa para ampliar.");
                }
                int idResultado = idRenta;
                if (actual.get("idVenta") == null) {
                    Jdbc.ejecutar(conexion, """
                            WITH nuevo AS (
                                SELECT id_renta,
                                       GREATEST(COALESCE(hora_fin, CURRENT_TIMESTAMP), CURRENT_TIMESTAMP)
                                           + (? * INTERVAL '1 minute') AS fin_nuevo
                                  FROM renta_computo WHERE id_renta = ?
                            )
                            UPDATE renta_computo r
                               SET hora_fin = n.fin_nuevo,
                                   monto_calculado = ROUND((r.tarifa_por_hora
                                       * EXTRACT(EPOCH FROM (n.fin_nuevo - r.hora_inicio)) / 3600)::numeric, 0)
                              FROM nuevo n WHERE r.id_renta = n.id_renta
                            """, minutos, idRenta);
                } else {
                    BigDecimal tarifa = (BigDecimal) actual.get("tarifaPorHora");
                    BigDecimal montoExtra = tarifa.multiply(BigDecimal.valueOf(minutos))
                            .divide(BigDecimal.valueOf(60), 0, RoundingMode.HALF_UP);
                    Map<String, Object> nueva = Jdbc.uno(conexion, """
                            WITH anterior AS (
                                UPDATE renta_computo
                                   SET estado_renta = 'Cobrada'
                                 WHERE id_renta = ?
                                RETURNING id_equipo,
                                          GREATEST(COALESCE(hora_fin, CURRENT_TIMESTAMP), CURRENT_TIMESTAMP)
                                              + (? * INTERVAL '1 minute') AS fin_nuevo
                            )
                            INSERT INTO renta_computo
                                (id_equipo, hora_inicio, hora_fin, tarifa_por_hora, monto_calculado, estado_renta)
                            SELECT id_equipo, CURRENT_TIMESTAMP, fin_nuevo, ?, ?, 'En uso'
                              FROM anterior
                            RETURNING id_renta AS "idRenta"
                            """, idRenta, minutos, tarifa, montoExtra);
                    idResultado = ((Number) nueva.get("idRenta")).intValue();
                }
                conexion.commit();
                return porId(sucursal, idResultado);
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

    /** Finaliza la sesión, conserva el estado de cobro y libera el equipo. */
    public Map<String, Object> terminar(int sucursal, int idRenta) throws SQLException {
        try (Connection conexion = ConexionBD.obtenerConexion()) {
            boolean autoCommit = conexion.getAutoCommit();
            conexion.setAutoCommit(false);
            try {
                Map<String, Object> terminada = Jdbc.uno(conexion, """
                        UPDATE renta_computo r
                           SET hora_fin = CASE WHEN r.hora_fin IS NULL OR r.hora_fin > CURRENT_TIMESTAMP
                                               THEN CURRENT_TIMESTAMP ELSE r.hora_fin END,
                               estado_renta = CASE WHEN r.id_venta IS NOT NULL THEN 'Cobrada' ELSE 'Por cobrar' END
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
        if (minutos < 15 || minutos > 60 || minutos % 15 != 0) {
            throw new ApiException(400, "El tiempo debe estar entre 15 minutos y 1 hora, en bloques de 15 minutos.");
        }
    }

    private static boolean esRentaComputo(String tipo) {
        return tipo != null && tipo.trim().toLowerCase(java.util.Locale.ROOT)
                .replace("ó", "o").equals("renta de computo");
    }
}
