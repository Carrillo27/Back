package extra.servicio;

import extra.config.ConfiguracionServidor;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonReader;
import jakarta.json.JsonValue;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Genera el análisis ejecutivo e insights para los reportes de ventas mediante la API REST
 * de Gemini (configurada con GEMINI_API_KEY). Nunca envía datos personales de usuarios ni clientes,
 * e incluye un respaldo determinístico cuando la clave o la red no están disponibles.
 */
public final class AnalisisReportesIA {
    private static final Logger LOGGER = Logger.getLogger(AnalisisReportesIA.class.getName());
    private static final String MODELO_POR_DEFECTO = "gemini-3.1-flash-lite";
    private static final List<String> MODELOS_RESPALDO = List.of(
            "gemini-3.1-flash-lite-preview",
            "gemini-3-flash-preview",
            "gemini-3-flash",
            "gemini-2.5-flash-lite",
            "gemini-2.5-flash"
    );
    private static final String URL_BASE_POR_DEFECTO = "https://generativelanguage.googleapis.com/v1beta/models";
    private static final HttpClient CLIENTE = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(8))
            .build();

    private static final String INSTRUCCIONES_SISTEMA = """
            Eres un analista financiero y operativo de "Papelería Sol" (tienda de papelería, impresiones/copias y renta de equipos de cómputo en México).
            Tu tarea es redactar un análisis ejecutivo breve, preciso y accionable del periodo consultado.

            REGLAS OBLIGATORIAS:
            1. Basa cada cifra, porcentaje, producto o método de pago EXCLUSIVAMENTE en los datos reales del JSON recibido. Nunca inventes números, productos ni fechas.
            2. Usa español claro y directo, con formato de moneda mexicana MXN (ejemplo: $534.00).
            3. Respeta estrictamente el esquema JSON solicitado (no agregues texto fuera del JSON ni saludos).
            4. En "resumenEjecutivo" (máximo 65 palabras): resume el desempeño global del periodo (ingreso total, tickets cobrados, ticket promedio, rubro líder y utilidad estimada en productos).
            5. En "focosAtencion" (2 a 3 viñetas cortas de máx. 24 palabras): destaca riesgos o hallazgos reales (artículos en stock bajo o agotados, alta concentración en un producto o método de pago, o rubros sin movimiento).
            6. En "recomendaciones" (exactamente 3 viñetas concretas de máx. 25 palabras): acciones prácticas de reabastecimiento, impulso de servicios/cómputo o control de caja derivadas directamente de los datos.
            7. Si ticketsCobrados es 0, explica que no hubo ventas cobradas en el periodo y orienta las recomendaciones al inventario crítico y reactivación de ventas.""";

    private AnalisisReportesIA() { }

    public static Map<String, Object> generar(
            String sucursal,
            LocalDate desde,
            LocalDate hasta,
            Map<String, Object> resumen,
            List<Map<String, Object>> metodosPago,
            List<Map<String, Object>> topProductos,
            List<Map<String, Object>> stockBajo
    ) {
        String apiKey = ConfiguracionServidor.obtener("GEMINI_API_KEY", "").trim();
        String modelo = ConfiguracionServidor.obtener("GEMINI_MODEL", MODELO_POR_DEFECTO).trim();
        if (modelo.isEmpty()) modelo = MODELO_POR_DEFECTO;

        if (apiKey.isEmpty()) {
            return respaldo(
                    sucursal, desde, hasta, resumen, metodosPago, topProductos, stockBajo,
                    "Análisis calculado automáticamente (configura GEMINI_API_KEY en el servidor para activar Gemini IA)."
            );
        }

        String baseUrl = ConfiguracionServidor.obtener("GEMINI_API_URL", URL_BASE_POR_DEFECTO).trim();
        if (baseUrl.endsWith("/")) baseUrl = baseUrl.substring(0, baseUrl.length() - 1);

        String payloadDatos = construirJsonMetricas(sucursal, desde, hasta, resumen, metodosPago, topProductos, stockBajo);
        String cuerpoPeticion = construirCuerpoGemini(payloadDatos);

        List<String> candidatos = new ArrayList<>();
        candidatos.add(modelo);
        for (String alt : MODELOS_RESPALDO) {
            if (!alt.equalsIgnoreCase(modelo)) candidatos.add(alt);
        }

        int ultimoStatus = 0;
        boolean huboTimeout = false;
        boolean huboErrorRed = false;
        List<String> traza = new ArrayList<>();

        for (String candidato : candidatos) {
            ResultadoIntento r = intentarModelo(baseUrl, candidato, apiKey, cuerpoPeticion);
            if (r.analisis != null) return r.analisis;
            if (r.fatalConfig) {
                return respaldo(
                        sucursal, desde, hasta, resumen, metodosPago, topProductos, stockBajo,
                        "La clave o configuración de Gemini requiere revisión (HTTP " + r.status + "); se muestra el resumen calculado automáticamente."
                );
            }
            if (r.status > 0) {
                ultimoStatus = r.status;
                traza.add(candidato + ": " + r.status);
            } else if (r.timeout) {
                huboTimeout = true;
                traza.add(candidato + ": timeout");
            } else if (r.errorRed) {
                huboErrorRed = true;
                traza.add(candidato + ": red");
            }
            if (r.interrumpido) {
                return respaldo(
                        sucursal, desde, hasta, resumen, metodosPago, topProductos, stockBajo,
                        "La consulta de IA fue interrumpida; se muestra el resumen calculado automáticamente."
                );
            }
        }

        // Si ningún candidato fijo respondió, descubre modelos compatibles habilitados en la API key actual.
        for (String extra : descubrirModelosCompatibles(baseUrl, apiKey, candidatos)) {
            ResultadoIntento r = intentarModelo(baseUrl, extra, apiKey, cuerpoPeticion);
            if (r.analisis != null) return r.analisis;
            if (r.status > 0) {
                ultimoStatus = r.status;
                traza.add(extra + ": " + r.status);
            } else if (r.timeout) {
                huboTimeout = true;
                traza.add(extra + ": timeout");
            }
            if (r.interrumpido) break;
        }

        String detalle = traza.isEmpty() ? "" : " (" + String.join(", ", traza.subList(0, Math.min(3, traza.size()))) + ")";
        String aviso;
        if (ultimoStatus == 429) {
            aviso = "Se alcanzó el límite temporal de consultas de Gemini" + detalle + "; se muestra el resumen calculado automáticamente.";
        } else if (ultimoStatus >= 500) {
            aviso = "El servicio de IA estuvo temporalmente saturado" + detalle + "; se muestra el resumen calculado automáticamente.";
        } else if (ultimoStatus == 404) {
            aviso = "No se encontró un modelo de Gemini habilitado para esta clave" + detalle + "; se muestra el resumen calculado automáticamente.";
        } else if (huboTimeout) {
            aviso = "El servicio de IA tardó demasiado en responder" + detalle + "; se muestra el resumen calculado automáticamente.";
        } else if (huboErrorRed) {
            aviso = "No fue posible conectar con el servicio de IA" + detalle + "; se muestra el resumen calculado automáticamente.";
        } else {
            aviso = "No fue posible obtener respuesta de IA en este momento" + detalle + "; se muestra el resumen calculado automáticamente.";
        }
        return respaldo(sucursal, desde, hasta, resumen, metodosPago, topProductos, stockBajo, aviso);
    }

    private static final class ResultadoIntento {
        Map<String, Object> analisis;
        int status;
        boolean timeout;
        boolean errorRed;
        boolean fatalConfig;
        boolean interrumpido;
    }

    private static ResultadoIntento intentarModelo(String baseUrl, String candidato, String apiKey, String cuerpoPeticion) {
        ResultadoIntento res = new ResultadoIntento();
        String endpoint = baseUrl + "/" + candidato + ":generateContent";
        try {
            HttpRequest solicitud = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(35))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .header("x-goog-api-key", apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(cuerpoPeticion, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> respuesta = CLIENTE.send(solicitud, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = respuesta.statusCode();
            if (status >= 200 && status < 300) {
                Map<String, Object> analisis = extraerRespuesta(respuesta.body(), candidato);
                if (analisis != null) {
                    res.analisis = analisis;
                    return res;
                }
                LOGGER.log(Level.WARNING, "Gemini ({0}) devolvió formato inesperado: {1}",
                        new Object[]{candidato, truncar(respuesta.body(), 240)});
                res.status = 502;
                return res;
            }
            res.status = status;
            LOGGER.log(Level.WARNING, "Gemini ({0}) devolvió HTTP {1}: {2}",
                    new Object[]{candidato, status, truncar(respuesta.body(), 220)});
            if (status == 401 || status == 403) {
                res.fatalConfig = true;
                return res;
            }
            if (esReintentable(status)) Thread.sleep(300);
        } catch (HttpTimeoutException ex) {
            res.timeout = true;
            LOGGER.log(Level.WARNING, "Tiempo de espera agotado al consultar Gemini (" + candidato + ")", ex);
        } catch (IOException | RuntimeException ex) {
            res.errorRed = true;
            LOGGER.log(Level.WARNING, "Error al consultar Gemini (" + candidato + ")", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            res.interrumpido = true;
        }
        return res;
    }

    private static List<String> descubrirModelosCompatibles(String baseUrl, String apiKey, List<String> yaProbados) {
        List<String> encontrados = new ArrayList<>();
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl))
                    .timeout(Duration.ofSeconds(8))
                    .header("x-goog-api-key", apiKey)
                    .GET()
                    .build();
            HttpResponse<String> resp = CLIENTE.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) return encontrados;
            try (JsonReader reader = Json.createReader(new StringReader(resp.body()))) {
                JsonObject raiz = reader.readObject();
                JsonArray modelos = raiz.getJsonArray("models");
                if (modelos == null) return encontrados;
                for (JsonValue item : modelos) {
                    if (item.getValueType() != JsonValue.ValueType.OBJECT) continue;
                    JsonObject obj = item.asJsonObject();
                    String nombre = obj.getString("name", "").replaceFirst("^models/", "");
                    String lower = nombre.toLowerCase();
                    if (!lower.contains("gemini") || lower.contains("tts") || lower.contains("image")
                            || lower.contains("embedding") || lower.contains("audio") || lower.contains("live")
                            || lower.contains("computer") || lower.contains("robotics")) {
                        continue;
                    }
                    if (yaProbados.stream().anyMatch(m -> m.equalsIgnoreCase(nombre))) continue;
                    JsonArray metodos = obj.getJsonArray("supportedGenerationMethods");
                    boolean soportaGen = false;
                    if (metodos != null) {
                        for (JsonValue m : metodos) {
                            if (m.toString().contains("generateContent")) { soportaGen = true; break; }
                        }
                    }
                    if (soportaGen) {
                        if (lower.contains("flash")) encontrados.add(0, nombre);
                        else encontrados.add(nombre);
                    }
                }
            }
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "No se pudo consultar catálogo de modelos Gemini", ex);
        }
        return encontrados.size() > 3 ? encontrados.subList(0, 3) : encontrados;
    }

    private static String truncar(String s, int max) {
        if (s == null) return "";
        String limpio = s.replaceAll("\\s+", " ").trim();
        return limpio.length() <= max ? limpio : limpio.substring(0, max) + "…";
    }

    private static boolean esReintentable(int status) {
        return status == 429 || status == 500 || status == 502 || status == 503 || status == 504;
    }

    private static String construirJsonMetricas(
            String sucursal,
            LocalDate desde,
            LocalDate hasta,
            Map<String, Object> resumen,
            List<Map<String, Object>> metodosPago,
            List<Map<String, Object>> topProductos,
            List<Map<String, Object>> stockBajo
    ) {
        JsonObjectBuilder rBuilder = Json.createObjectBuilder()
                .add("ingresoTotal", numero(resumen, "ingresoTotal"))
                .add("ticketsCobrados", entero(resumen, "ticketsCobrados"))
                .add("ticketPromedio", numero(resumen, "ticketPromedio"))
                .add("ticketMinimo", numero(resumen, "ticketMinimo"))
                .add("ticketMaximo", numero(resumen, "ticketMaximo"))
                .add("ingresoProductos", numero(resumen, "ingresoProductos"))
                .add("utilidadProductos", numero(resumen, "utilidadProductos"))
                .add("ingresoServicios", numero(resumen, "ingresoServicios"))
                .add("ingresoRentaComputo", numero(resumen, "ingresoRentaComputo"));

        JsonArrayBuilder mpBuilder = Json.createArrayBuilder();
        for (Map<String, Object> mp : metodosPago) {
            mpBuilder.add(Json.createObjectBuilder()
                    .add("metodo", texto(mp.get("metodo")))
                    .add("tipo", texto(mp.get("tipo")))
                    .add("tickets", entero(mp, "tickets"))
                    .add("total", numero(mp, "total")));
        }

        JsonArrayBuilder topBuilder = Json.createArrayBuilder();
        int limiteTop = Math.min(8, topProductos.size());
        for (int i = 0; i < limiteTop; i++) {
            Map<String, Object> p = topProductos.get(i);
            topBuilder.add(Json.createObjectBuilder()
                    .add("nombre", texto(p.get("nombre")))
                    .add("cantidad", numero(p, "cantidad"))
                    .add("importe", numero(p, "importe")));
        }

        JsonArrayBuilder stockBuilder = Json.createArrayBuilder();
        int limiteStock = Math.min(10, stockBajo.size());
        for (int i = 0; i < limiteStock; i++) {
            Map<String, Object> s = stockBajo.get(i);
            stockBuilder.add(Json.createObjectBuilder()
                    .add("nombre", texto(s.get("nombre")))
                    .add("stockActual", entero(s, "stockActual"))
                    .add("stockMinimo", entero(s, "stockMinimo"))
                    .add("faltante", entero(s, "faltante")));
        }

        return Json.createObjectBuilder()
                .add("sucursal", sucursal)
                .add("periodo", Json.createObjectBuilder().add("desde", desde.toString()).add("hasta", hasta.toString()))
                .add("resumen", rBuilder)
                .add("metodosPago", mpBuilder)
                .add("topProductos", topBuilder)
                .add("productosStockBajo", stockBuilder)
                .build().toString();
    }

    private static String construirCuerpoGemini(String payloadDatos) {
        JsonObject esquema = Json.createObjectBuilder()
                .add("type", "OBJECT")
                .add("properties", Json.createObjectBuilder()
                        .add("resumenEjecutivo", Json.createObjectBuilder()
                                .add("type", "STRING")
                                .add("description", "Párrafo ejecutivo de máximo 65 palabras sobre los resultados del periodo."))
                        .add("focosAtencion", Json.createObjectBuilder()
                                .add("type", "ARRAY")
                                .add("items", Json.createObjectBuilder().add("type", "STRING"))
                                .add("description", "De 2 a 3 hallazgos o alertas concretas basadas en inventario y ventas."))
                        .add("recomendaciones", Json.createObjectBuilder()
                                .add("type", "ARRAY")
                                .add("items", Json.createObjectBuilder().add("type", "STRING"))
                                .add("description", "Exactamente 3 recomendaciones prácticas y accionables para el negocio.")))
                .add("required", Json.createArrayBuilder()
                        .add("resumenEjecutivo")
                        .add("focosAtencion")
                        .add("recomendaciones"))
                .build();

        return Json.createObjectBuilder()
                .add("system_instruction", Json.createObjectBuilder()
                        .add("parts", Json.createArrayBuilder()
                                .add(Json.createObjectBuilder().add("text", INSTRUCCIONES_SISTEMA))))
                .add("contents", Json.createArrayBuilder()
                        .add(Json.createObjectBuilder()
                                .add("role", "user")
                                .add("parts", Json.createArrayBuilder()
                                        .add(Json.createObjectBuilder().add("text",
                                                "Analiza estas métricas de Papelería Sol y genera el JSON estructurado:\n" + payloadDatos)))))
                .add("generationConfig", Json.createObjectBuilder()
                        .add("temperature", 0.2)
                        .add("maxOutputTokens", 2048)
                        .add("responseMimeType", "application/json")
                        .add("responseSchema", esquema))
                .build().toString();
    }

    private static Map<String, Object> extraerRespuesta(String body, String modelo) {
        try (JsonReader reader = Json.createReader(new StringReader(body))) {
            JsonObject raiz = reader.readObject();
            JsonArray candidatos = raiz.getJsonArray("candidates");
            if (candidatos == null || candidatos.isEmpty()) return null;
            JsonObject candidato0 = candidatos.getJsonObject(0);
            String finishReason = candidato0.getString("finishReason", "");
            JsonObject content = candidato0.getJsonObject("content");
            if (content == null) return null;
            JsonArray parts = content.getJsonArray("parts");
            if (parts == null || parts.isEmpty()) return null;

            List<String> textos = new ArrayList<>();
            for (JsonValue v : parts) {
                if (v.getValueType() != JsonValue.ValueType.OBJECT) continue;
                JsonObject part = v.asJsonObject();
                if (part.getBoolean("thought", false)) continue;
                String t = part.getString("text", "").trim();
                if (!t.isEmpty()) textos.add(t);
            }
            if (textos.isEmpty()) {
                LOGGER.log(Level.WARNING, "Gemini ({0}) no incluyó partes de texto útil (finishReason={1}).",
                        new Object[]{modelo, finishReason});
                return null;
            }

            // Prueba primero las partes finales (donde suele venir la respuesta JSON tras pensamiento) y luego concatenadas.
            for (int i = textos.size() - 1; i >= 0; i--) {
                Map<String, Object> parsed = parsearJsonAnalisis(textos.get(i), modelo);
                if (parsed != null) return parsed;
            }
            if (textos.size() > 1) {
                Map<String, Object> parsed = parsearJsonAnalisis(String.join("\n", textos), modelo);
                if (parsed != null) return parsed;
            }
            LOGGER.log(Level.WARNING, "Gemini ({0}) devolvió texto no interpretable como análisis (finishReason={1}).",
                    new Object[]{modelo, finishReason});
            return null;
        } catch (RuntimeException ex) {
            LOGGER.log(Level.WARNING, "No se pudo interpretar la respuesta de Gemini (" + modelo + ")", ex);
            return null;
        }
    }

    private static Map<String, Object> parsearJsonAnalisis(String textoJson, String modelo) {
        String limpio = textoJson == null ? "" : textoJson.trim();
        if (limpio.startsWith("```")) {
            limpio = limpio.replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", "");
        }
        int inicio = limpio.indexOf('{');
        int fin = limpio.lastIndexOf('}');
        if (inicio < 0 || fin <= inicio) return null;
        limpio = limpio.substring(inicio, fin + 1);

        try (JsonReader inner = Json.createReader(new StringReader(limpio))) {
            JsonObject analisis = inner.readObject();
            String resumenEjecutivo = analisis.getString("resumenEjecutivo", "").trim();
            List<String> focos = listaCadenas(analisis.getJsonArray("focosAtencion"));
            List<String> recs = listaCadenas(analisis.getJsonArray("recomendaciones"));
            if (resumenEjecutivo.isEmpty() || recs.isEmpty()) return null;

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("origen", "ia");
            out.put("modelo", modelo);
            out.put("resumenEjecutivo", resumenEjecutivo);
            out.put("focosAtencion", focos);
            out.put("recomendaciones", recs);
            out.put("aviso", "");
            return out;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static List<String> listaCadenas(JsonArray arr) {
        List<String> res = new ArrayList<>();
        if (arr == null) return res;
        for (JsonValue v : arr) {
            String s = v.getValueType() == JsonValue.ValueType.STRING
                    ? ((jakarta.json.JsonString) v).getString().trim()
                    : v.toString().trim();
            if (!s.isEmpty()) res.add(s);
        }
        return res;
    }

    private static Map<String, Object> respaldo(
            String sucursal,
            LocalDate desde,
            LocalDate hasta,
            Map<String, Object> resumen,
            List<Map<String, Object>> metodosPago,
            List<Map<String, Object>> topProductos,
            List<Map<String, Object>> stockBajo,
            String aviso
    ) {
        BigDecimal ingreso = numero(resumen, "ingresoTotal");
        int tickets = entero(resumen, "ticketsCobrados");
        BigDecimal promedio = numero(resumen, "ticketPromedio");
        BigDecimal utilidad = numero(resumen, "utilidadProductos");
        BigDecimal ingProd = numero(resumen, "ingresoProductos");
        BigDecimal ingServ = numero(resumen, "ingresoServicios");
        BigDecimal ingPc = numero(resumen, "ingresoRentaComputo");

        String resumenTxt;
        List<String> focos = new ArrayList<>();
        List<String> recs = new ArrayList<>();

        if (tickets == 0) {
            resumenTxt = String.format(
                    "En %s no se registraron ventas cobradas entre el %s y el %s.",
                    sucursal, desde, hasta);
            focos.add("No hay ingresos cobrados ni tickets cerrados en el rango consultado.");
            if (!stockBajo.isEmpty()) {
                focos.add("Se detectan " + stockBajo.size() + " productos en stock bajo o agotado que requieren atención.");
            }
            recs.add("Verificar si el rango de fechas elegido corresponde al periodo operativo deseado.");
            recs.add("Revisar la apertura de turno de caja antes de registrar nuevas operaciones.");
            recs.add(stockBajo.isEmpty()
                    ? "Mantener actualizado el catálogo de productos y precios vigentes de servicios."
                    : "Reabastecer los artículos por debajo del stock mínimo antes del próximo turno.");
        } else {
            String rubroLider = ingProd.compareTo(ingServ) >= 0 && ingProd.compareTo(ingPc) >= 0
                    ? "productos de papelería"
                    : (ingServ.compareTo(ingPc) >= 0 ? "servicios e impresiones" : "renta de cómputo");
            resumenTxt = String.format(
                    "En %s se cobraron %d tickets por un total de $%s (promedio de $%s por ticket), impulsados por %s, con utilidad bruta estimada en productos de $%s.",
                    sucursal, tickets, fmt(ingreso), fmt(promedio), rubroLider, fmt(utilidad));

            if (!topProductos.isEmpty()) {
                Map<String, Object> top1 = topProductos.get(0);
                focos.add("Artículo líder del periodo: " + texto(top1.get("nombre"))
                        + " (" + fmtCantidad(numero(top1, "cantidad")) + " unidades).");
            }
            if (!metodosPago.isEmpty() && ingreso.compareTo(BigDecimal.ZERO) > 0) {
                Map<String, Object> mp1 = metodosPago.get(0);
                BigDecimal pct = numero(mp1, "total").multiply(BigDecimal.valueOf(100))
                        .divide(ingreso, 1, RoundingMode.HALF_UP);
                focos.add("El método " + texto(mp1.get("metodo")) + " concentró el " + pct + "% del ingreso total.");
            }
            if (!stockBajo.isEmpty()) {
                Map<String, Object> crit = stockBajo.get(0);
                focos.add("Alerta de inventario: " + stockBajo.size() + " productos en mínimo; el más crítico es "
                        + texto(crit.get("nombre")) + " (" + entero(crit, "stockActual") + " disponibles).");
            }

            if (!stockBajo.isEmpty()) {
                recs.add("Priorizar el resurtido de " + texto(stockBajo.get(0).get("nombre"))
                        + " (actual: " + entero(stockBajo.get(0), "stockActual")
                        + ", mínimo: " + entero(stockBajo.get(0), "stockMinimo") + ").");
            } else {
                recs.add("Mantener el nivel actual de existencias revisando semanalmente los artículos de mayor rotación.");
            }
            if (ingPc.compareTo(BigDecimal.ZERO) == 0) {
                recs.add("Promover las sesiones de renta de cómputo en mostrador, ya que no registraron ingresos en este periodo.");
            } else {
                recs.add("Aprovechar la demanda de " + rubroLider + " ofreciendo paquetes combinados en mostrador.");
            }
            recs.add("Conciliar el cierre de caja verificando especialmente los cobros registrados por "
                    + (metodosPago.isEmpty() ? "efectivo" : texto(metodosPago.get(0).get("metodo"))) + ".");
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("origen", "respaldo");
        out.put("modelo", "local");
        out.put("resumenEjecutivo", resumenTxt);
        out.put("focosAtencion", focos);
        out.put("recomendaciones", recs);
        out.put("aviso", aviso);
        return out;
    }

    private static BigDecimal numero(Map<String, Object> m, String clave) {
        if (m == null || m.get(clave) == null) return BigDecimal.ZERO;
        Object val = m.get(clave);
        if (val instanceof BigDecimal bd) return bd.setScale(2, RoundingMode.HALF_UP);
        if (val instanceof Number n) return BigDecimal.valueOf(n.doubleValue()).setScale(2, RoundingMode.HALF_UP);
        return new BigDecimal(val.toString()).setScale(2, RoundingMode.HALF_UP);
    }

    private static int entero(Map<String, Object> m, String clave) {
        if (m == null || m.get(clave) == null) return 0;
        Object val = m.get(clave);
        return val instanceof Number n ? n.intValue() : Integer.parseInt(val.toString());
    }

    private static String texto(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String fmt(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String fmtCantidad(BigDecimal v) {
        return v.stripTrailingZeros().scale() <= 0
                ? v.setScale(0, RoundingMode.HALF_UP).toPlainString()
                : v.stripTrailingZeros().toPlainString();
    }
}
