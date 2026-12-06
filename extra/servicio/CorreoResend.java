package extra.servicio;

import extra.config.ConfiguracionServidor;
import extra.http.ApiException;
import jakarta.json.Json;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import javax.net.ssl.SSLException;

/** Envío de mensajes mediante la API HTTP de Resend. La clave nunca se guarda en el repositorio. */
public final class CorreoResend {
    private static final String URL_POR_DEFECTO = "https://api.resend.com/emails";
    private static final HttpClient CLIENTE = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private CorreoResend() { }

    public static void enviarCodigo(String destinatario, String codigo) {
        String apiKey = valor("RESEND_API_KEY", "");
        if (apiKey.isBlank()) {
            throw new ApiException(503, "El envío de códigos no está configurado. Falta RESEND_API_KEY en el backend.");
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
        HttpRequest solicitud;
        try {
            solicitud = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(20))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(cuerpo, StandardCharsets.UTF_8))
                    .build();
        } catch (IllegalArgumentException ex) {
            // No conservar la excepción: podría incluir una URL o cabecera privada.
            throw new ApiException(503, "La configuración del servicio de correo no es válida. Revisa la URL y la clave de Resend.");
        }
        try {
            HttpResponse<Void> respuesta = CLIENTE.send(solicitud, HttpResponse.BodyHandlers.discarding());
            if (respuesta.statusCode() < 200 || respuesta.statusCode() >= 300) {
                throw rechazo(respuesta.statusCode());
            }
        } catch (SSLException ex) {
            throw new ApiException(503, "No se pudo establecer una conexión segura con el servicio de correo. Revisa los certificados del backend.", ex);
        } catch (HttpTimeoutException ex) {
            throw new ApiException(503, "El servicio de correo tardó demasiado en responder. Intenta nuevamente más tarde.", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ApiException(503, "Se interrumpió el envío del código de recuperación. Intenta nuevamente.", ex);
        } catch (IOException ex) {
            throw new ApiException(503, "No fue posible contactar al servicio de correo. Intenta nuevamente más tarde.", ex);
        }
    }

    private static ApiException rechazo(int estado) {
        String mensaje = switch (estado) {
            case 401 -> "El proveedor de correo rechazó la credencial. Revisa RESEND_API_KEY en el backend.";
            case 403 -> "El proveedor de correo no autorizó el envío. Revisa la clave, el remitente y el destinatario configurados.";
            case 400, 422 -> "El proveedor de correo rechazó los datos del envío. Revisa el remitente y el destinatario configurados.";
            case 429 -> "El servicio de correo alcanzó su límite de envíos. Intenta nuevamente más tarde.";
            default -> "No fue posible enviar el código de recuperación. Intenta nuevamente más tarde.";
        };
        // Conservar el estado para diagnóstico, sin exponer el cuerpo de la respuesta del proveedor.
        return new ApiException(503, mensaje + " (Correo HTTP " + estado + ").");
    }

    private static String valor(String nombre, String predeterminado) {
        return ConfiguracionServidor.obtener(nombre, predeterminado).trim();
    }
}
