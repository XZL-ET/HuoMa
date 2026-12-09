package com.bookstore.qrcode.config;

import io.undertow.Undertow;
import io.undertow.servlet.Servlets;
import io.undertow.servlet.api.DeploymentInfo;
import io.undertow.servlet.api.DeploymentManager;
import io.undertow.servlet.api.FilterInfo;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression for the Undertow servlet {@code getWriter()} multibyte truncation: a Thymeleaf page
 * over ~32KB containing Chinese was cut mid-script on production (only the static school/phone
 * blocks rendered). The bridge filter routes {@code getWriter()} through {@code getOutputStream()},
 * which does not truncate.
 */
class ResponseWriterBridgeFilterTest {

    /** Large multibyte body well beyond Undertow's ~32KB writer buffer. */
    static String bigChinese() {
        StringBuilder sb = new StringBuilder();
        sb.append("<html><body><script>\n");
        for (int i = 0; i < 20000; i++) sb.append('中');
        sb.append("\nrenderSchema(); TAIL_MARKER\n</script></body></html>");
        return sb.toString();
    }

    public static class BigServlet extends HttpServlet {
        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            resp.setContentType("text/html;charset=UTF-8");
            resp.getWriter().write(bigChinese());
        }
    }

    private static int runAndGet(boolean withBridge) throws Exception {
        int port;
        try (ServerSocket ss = new ServerSocket(0)) { port = ss.getLocalPort(); }

        DeploymentInfo di = Servlets.deployment()
            .setClassLoader(ResponseWriterBridgeFilterTest.class.getClassLoader())
            .setContextPath("/")
            .setDeploymentName("bridge.war")
            .addServlet(Servlets.servlet("big", BigServlet.class).addMapping("/doc/*"));
        if (withBridge) {
            di.addFilter(new FilterInfo("bridge", ResponseWriterBridgeFilter.class));
            di.addFilterUrlMapping("bridge", "/doc/*", DispatcherType.REQUEST);
        }
        DeploymentManager dm = Servlets.defaultContainer().addDeployment(di);
        dm.deploy();
        Undertow server = Undertow.builder().addHttpListener(port, "127.0.0.1").setHandler(dm.start()).build();
        server.start();
        try {
            HttpClient client = HttpClient.newHttpClient();
            HttpRequest request = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/doc/fill")).GET().build();
            HttpResponse<String> resp = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String body = resp.body();
            int bytes = body.getBytes(StandardCharsets.UTF_8).length;
            System.out.println("BRIDGE withBridge=" + withBridge + " http=" + resp.statusCode()
                + " bytes=" + bytes + " endsMarker=" + body.trim().endsWith("</html>"));
            return bytes;
        } finally {
            server.stop();
            dm.undeploy();
        }
    }

    @Test
    void largeMultibyteResponse_isComplete_withBridge() throws Exception {
        int expectedBytes = bigChinese().getBytes(StandardCharsets.UTF_8).length;
        int bridgedBytes = runAndGet(true);
        assertEquals(expectedBytes, bridgedBytes, "bridged response must be byte-complete");

        int rawBytes = runAndGet(false);
        // Documents the Undertow ServletPrintWriter bug the filter defends against. If this ever
        // starts passing after an Undertow upgrade, the bridge filter may be removable.
        assertTrue(rawBytes < expectedBytes,
            "expected raw getWriter() to truncate; got " + rawBytes + " of " + expectedBytes);
    }
}
