package ptshot;

import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;

/** Rendering an untrusted page must never contact a server (it would reveal the tester's address). */
public class HtmlSelfTest {
    static int fails;

    static void check(String n, boolean ok) {
        System.out.println((ok ? "PASS  " : "FAIL  ") + n);
        if (!ok) fails++;
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        try (ServerSocket trap = new ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))) {
            trap.setSoTimeout(1500);
            String u = "http://127.0.0.1:" + trap.getLocalPort() + "/beacon.gif";
            String page = "<html><head><link rel=stylesheet href='" + u + "'><style>@import url(" + u + "); body{background:url(" + u + ")} p{list-style-image:url(" + u + ")}</style>"
                    + "<script src='" + u + "'></script></head><body background='" + u + "'>"
                    + "<img src='" + u + "' alt='pixel'><IMG SRC=\"" + u + "\"><img srcset='" + u + " 2x' src=x>"
                    + "<video src='" + u + "' poster='" + u + "'></video><audio src='" + u + "'></audio><picture><source srcset='" + u + "'><img src='" + u + "'></picture>"
                    + "<input type=image src='" + u + "'><svg><image href='" + u + "'/></svg><iframe src='" + u + "'></iframe><object data='" + u + "'></object>"
                    + "<table background='" + u + "'><tr><td background='" + u + "'>cell</td></tr></table>"
                    + "<p style=\"background-image:url('" + u + "')\">Visible text with data=1 and src=2 stays</p></body></html>";
            String clean = Html.sanitize(page);
            check("no address survives in the sanitised page", !clean.contains("127.0.0.1"));
            check("text that merely looks like an attribute is kept", clean.contains("data=1 and src=2"));
            check("an image becomes a text placeholder", clean.contains("[image: pixel]"));
            Html.render(page, 600, 1.0);
            boolean contacted;
            try (Socket s = trap.accept()) {
                contacted = true;
            } catch (SocketTimeoutException e) {
                contacted = false;
            }
            check("rendering opened no connection", !contacted);
        }
        System.out.println(fails == 0 ? "\nALL PASSED" : "\n" + fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
