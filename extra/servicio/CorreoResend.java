package extra.servicio;

import jakarta.json.Json;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;

/** Envío de mensajes mediante la API HTTP de Resend. La clave nunca se guarda en el repositorio. */
public final class CorreoResend {
    private static final String URL_POR_DEFECTO = "https://api.resend.com/emails";

    private CorreoResend() { }

    public static void enviarCodigo(String destinatario, String codigo) throws SQLException {
        String apiKey = System.getenv("RESEND_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            throw new SQLException("Falta configurar RESEND_API_KEY en el entorno del backend.", "08001");
        }
        String remitente = valor("PAPELERIA_MAIL_FROM", "onboarding@resend.dev");
        String url = valor("PAPELERIA_RESEND_API_URL", URL_POR_DEFECTO);
        String html = "<p>Tu código de recuperación de Papelería Sol es:</p>"
                + "<p style=\"font-size:24px;font-weight:bold;letter-spacing:4px\">" + codigo + "</p>"
                + "<p>Vence en 10 minutos y solo puede utilizarse una vez.</p>";
        String cuerpo = Json.createObjectBuilder()
                .add("from", remitente)
                .add("to", Json.createArrayBuilder().add(destinatario))
                .add("subject", "Código de recuperación · Papelería Sol")
                .add("html", html)
                .build().toString();
        HttpRequest solicitud = HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(cuerpo, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> respuesta = HttpClient.newHttpClient().send(solicitud,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (respuesta.statusCode() < 200 || respuesta.statusCode() >= 300) {
                throw new SQLException("Resend rechazó el correo (HTTP " + respuesta.statusCode() + ").", "08001");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new SQLException("Se interrumpió el envío del correo.", "08001", ex);
        } catch (IOException | IllegalArgumentException ex) {
            throw new SQLException("No fue posible contactar al proveedor de correo.", "08001", ex);
        }
    }

    private static String valor(String nombre, String predeterminado) {
        String valor = System.getenv(nombre);
        return valor == null || valor.isBlank() ? predeterminado : valor.trim();
    }
}
