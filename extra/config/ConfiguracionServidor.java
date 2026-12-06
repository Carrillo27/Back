package extra.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Variables de Render o perfil privado de esta laptop; nunca secretos en el WAR. */
public final class ConfiguracionServidor {
    private static Properties archivo;
    private ConfiguracionServidor() { }

    public static String obtener(String nombre, String predeterminado) {
        String valor = System.getenv(nombre);
        if (valor != null && !valor.isBlank()) return valor;
        valor = propiedades().getProperty(nombre);
        // Compatibilidad con los archivos privados utilizados anteriormente.
        if (valor == null && "PAPELERIA_DB_PASSWORD".equals(nombre)) {
            valor = propiedades().getProperty("password");
        }
        return valor == null || valor.isBlank() ? predeterminado : valor;
    }

    private static synchronized Properties propiedades() {
        if (archivo == null) archivo = cargar();
        return archivo;
    }

    private static Properties cargar() {
        String personalizada = System.getenv("PAPELERIA_CONFIG_FILE");
        boolean explicita = personalizada != null && !personalizada.isBlank();
        Path ruta = explicita ? Path.of(personalizada)
                : Path.of(System.getProperty("user.home"), ".papeleria", "bank-render-nueva.properties");
        Properties propiedades = new Properties();
        if (!Files.exists(ruta)) {
            if (explicita) throw new IllegalStateException("No existe el archivo indicado por PAPELERIA_CONFIG_FILE.");
            return propiedades;
        }
        try (var reader = Files.newBufferedReader(ruta, StandardCharsets.UTF_8)) {
            propiedades.load(reader);
            return propiedades;
        } catch (IOException ex) {
            throw new IllegalStateException("No se pudo leer la configuracion privada del servidor.", ex);
        }
    }
}
