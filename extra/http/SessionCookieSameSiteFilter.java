package extra.http;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.annotation.WebFilter;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

import java.io.IOException;

/**
 * Refuerza SameSite en la cookie de sesión cuando el contenedor no conserva
 * el atributo configurado mediante SessionCookieConfig.
 *
 * La cookie solo se marca SameSite=None cuando ya es Secure. Así se evita
 * generar una cookie inválida en instalaciones locales HTTP.
 */
@WebFilter("/*")
public final class SessionCookieSameSiteFilter implements Filter {
    private static final String SESSION_COOKIE = "PAPELERIA2SESSION";

    @Override
    public void doFilter(ServletRequest request, ServletResponse response,
                         FilterChain chain) throws IOException, ServletException {
        if (response instanceof HttpServletResponse httpResponse) {
            chain.doFilter(request, new SameSiteResponse(httpResponse));
        } else {
            chain.doFilter(request, response);
        }
    }

    private static final class SameSiteResponse extends HttpServletResponseWrapper {
        private SameSiteResponse(HttpServletResponse response) {
            super(response);
        }

        @Override
        public void addCookie(Cookie cookie) {
            if (debeAjustarse(cookie)) {
                super.addHeader("Set-Cookie", serializar(cookie) + "; SameSite=None");
            } else {
                super.addCookie(cookie);
            }
        }

        @Override
        public void addHeader(String name, String value) {
            super.addHeader(name, ajustarCabecera(name, value));
        }

        @Override
        public void setHeader(String name, String value) {
            super.setHeader(name, ajustarCabecera(name, value));
        }

        private static String ajustarCabecera(String name, String value) {
            if (!"Set-Cookie".equalsIgnoreCase(name) || value == null
                    || !value.startsWith(SESSION_COOKIE + "=")
                    || !value.contains("; Secure")
                    || contieneSameSite(value)) {
                return value;
            }
            return value + "; SameSite=None";
        }

        private static boolean debeAjustarse(Cookie cookie) {
            return cookie != null
                    && SESSION_COOKIE.equals(cookie.getName())
                    && cookie.getSecure()
                    && !contieneSameSite(cookie.getComment());
        }

        private static boolean contieneSameSite(String value) {
            return value != null && value.toLowerCase(java.util.Locale.ROOT).contains("samesite=");
        }

        private static String serializar(Cookie cookie) {
            StringBuilder resultado = new StringBuilder(cookie.getName())
                    .append('=').append(cookie.getValue() == null ? "" : cookie.getValue());
            if (cookie.getDomain() != null && !cookie.getDomain().isBlank()) {
                resultado.append("; Domain=").append(cookie.getDomain());
            }
            if (cookie.getPath() != null && !cookie.getPath().isBlank()) {
                resultado.append("; Path=").append(cookie.getPath());
            }
            if (cookie.getMaxAge() >= 0) {
                resultado.append("; Max-Age=").append(cookie.getMaxAge());
            }
            if (cookie.getSecure()) resultado.append("; Secure");
            if (cookie.isHttpOnly()) resultado.append("; HttpOnly");
            return resultado.toString();
        }
    }
}
