import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;

public class NetProbe {
    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "direct";
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 1080;
        String url = args.length > 2 ? args[2] : "https://www.youtube.com/";
        Proxy proxy = null;
        if (mode.equals("socks")) {
            proxy = new Proxy(Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", port));
        }
        long start = System.currentTimeMillis();
        HttpURLConnection conn = null;
        try {
            URL u = new URL(url);
            conn = (HttpURLConnection) (proxy == null ? u.openConnection() : u.openConnection(proxy));
            if (conn instanceof HttpsURLConnection) {
                HttpsURLConnection h = (HttpsURLConnection) conn;
                h.setSSLSocketFactory(javax.net.ssl.SSLContext.getDefault().getSocketFactory());
            }
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 9; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36");
            conn.setRequestProperty("Accept", "*/*");
            conn.setRequestProperty("Connection", "close");
            int code = conn.getResponseCode();
            long len = conn.getContentLengthLong();
            String first = "";
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in != null) {
                BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
                first = br.readLine();
                br.close();
            }
            long ms = System.currentTimeMillis() - start;
            System.out.println("OK mode=" + mode + " url=" + url + " code=" + code + " len=" + len + " ms=" + ms + " first=" + (first == null ? "" : first.substring(0, Math.min(120, first.length()))));
        } catch (Throwable t) {
            long ms = System.currentTimeMillis() - start;
            System.out.println("FAIL mode=" + mode + " url=" + url + " ms=" + ms + " err=" + t.getClass().getName() + ": " + t.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
