package com.wificast;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.Collections;

public class MainActivity extends Activity {
    private static final int REQUEST_CAPTURE = 4101;
    private static final int PORT = 8765;
    private static final int WIDTH = 1280;
    private static final int HEIGHT = 720;

    private TextView status;
    private EditText receiverAddress;
    private MediaProjection projection;
    private ImageReader imageReader;
    private VirtualDisplay virtualDisplay;
    private ServerSocket serverSocket;
    private volatile boolean serverRunning = false;
    private volatile byte[] latestJpeg;
    private final Object frameLock = new Object();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildUi();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(28, 36, 28, 28);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(0xFFF4F6FA);

        TextView heading = new TextView(this);
        heading.setText("WiFi Screen Cast");
        heading.setTextSize(27);
        heading.setTextColor(0xFF17243A);
        heading.setGravity(Gravity.CENTER);
        root.addView(heading, new LinearLayout.LayoutParams(-1, -2));

        TextView intro = new TextView(this);
        intro.setText("שידור מסך מהטלפון אל המקרן בחיבור Wi-Fi מקומי");
        intro.setTextSize(16);
        intro.setTextColor(0xFF526078);
        intro.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(-1, -2);
        ip.topMargin = 14;
        ip.bottomMargin = 26;
        root.addView(intro, ip);

        Button start = new Button(this);
        start.setText("התחל שידור מהטלפון");
        root.addView(start, new LinearLayout.LayoutParams(-1, -2));
        start.setOnClickListener(v -> requestCapture());

        status = new TextView(this);
        status.setText("עדיין לא מתבצע שידור");
        status.setTextSize(15);
        status.setTextColor(0xFF26364F);
        status.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.topMargin = 18;
        sp.bottomMargin = 24;
        root.addView(status, sp);

        TextView receiveTitle = new TextView(this);
        receiveTitle.setText("פתיחת המקלט במקרן");
        receiveTitle.setTextSize(19);
        receiveTitle.setTextColor(0xFF17243A);
        root.addView(receiveTitle, new LinearLayout.LayoutParams(-1, -2));

        receiverAddress = new EditText(this);
        receiverAddress.setSingleLine(true);
        receiverAddress.setText("http://192.168.4.1:" + PORT);
        receiverAddress.setHint("כתובת השידור, לדוגמה http://192.168.4.1:8765");
        root.addView(receiverAddress, new LinearLayout.LayoutParams(-1, -2));

        Button open = new Button(this);
        open.setText("פתח כתובת במכשיר זה");
        root.addView(open, new LinearLayout.LayoutParams(-1, -2));
        open.setOnClickListener(v -> {
            String address = receiverAddress.getText().toString().trim();
            if (!address.startsWith("http://") && !address.startsWith("https://")) {
                address = "http://" + address;
            }
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(address)));
            } catch (Exception e) {
                status.setText("לא נמצא דפדפן לפתיחת הכתובת");
            }
        });

        TextView note = new TextView(this);
        note.setText("יש לחבר את הטלפון והמקרן לאותה רשת מקומית או לנקודת גישה. לאחר התחלת השידור, פתח במקרן את כתובת ה-IP שמופיעה כאן.");
        note.setTextSize(13);
        note.setTextColor(0xFF68758A);
        note.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-1, -2);
        np.topMargin = 24;
        root.addView(note, np);

        setContentView(root);
    }

    private void requestCapture() {
        MediaProjectionManager manager =
            (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_CAPTURE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_CAPTURE) return;
        if (resultCode != RESULT_OK || data == null) {
            status.setText("אישור שיתוף המסך בוטל");
            return;
        }
        try {
            MediaProjectionManager manager =
                (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            projection = manager.getMediaProjection(resultCode, data);
            imageReader = ImageReader.newInstance(WIDTH, HEIGHT, android.graphics.PixelFormat.RGBA_8888, 2);
            imageReader.setOnImageAvailableListener(reader -> {
                Image image = null;
                try {
                    image = reader.acquireLatestImage();
                    if (image == null) return;
                    Image.Plane plane = image.getPlanes()[0];
                    ByteBuffer buffer = plane.getBuffer();
                    int pixelStride = plane.getPixelStride();
                    int rowStride = plane.getRowStride();
                    int rowPadding = rowStride - pixelStride * WIDTH;
                    Bitmap padded = Bitmap.createBitmap(
                        WIDTH + rowPadding / pixelStride, HEIGHT, Bitmap.Config.ARGB_8888);
                    buffer.rewind();
                    padded.copyPixelsFromBuffer(buffer);
                    Bitmap frame = Bitmap.createBitmap(padded, 0, 0, WIDTH, HEIGHT);
                    padded.recycle();
                    java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                    frame.compress(Bitmap.CompressFormat.JPEG, 78, bytes);
                    frame.recycle();
                    synchronized (frameLock) { latestJpeg = bytes.toByteArray(); }
                } catch (Exception ignored) {
                } finally {
                    if (image != null) image.close();
                }
            }, null);
            virtualDisplay = projection.createVirtualDisplay(
                "WiFiScreenCast", WIDTH, HEIGHT, getResources().getDisplayMetrics().densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.getSurface(), null, null);
            startHttpServer();
        } catch (Exception e) {
            status.setText("שגיאה בהפעלת השידור: " + e.getMessage());
            stopCasting();
        }
    }

    private void startHttpServer() {
        if (serverRunning) return;
        serverRunning = true;
        new Thread(() -> {
            try {
                serverSocket = new ServerSocket(PORT);
                String ip = getLocalIpAddress();
                runOnUiThread(() -> {
                    receiverAddress.setText("http://" + ip + ":" + PORT);
                    status.setText("השידור פעיל\nכתובת למקרן: http://" + ip + ":" + PORT);
                });
                while (serverRunning) {
                    Socket client = serverSocket.accept();
                    new Thread(() -> serveClient(client), "cast-client").start();
                }
            } catch (Exception e) {
                if (serverRunning) runOnUiThread(() -> status.setText("שגיאת שרת: " + e.getMessage()));
            }
        }, "cast-http-server").start();
    }

    private void serveClient(Socket socket) {
        try (Socket client = socket;
             BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream()));
             OutputStream out = client.getOutputStream()) {
            String request = in.readLine();
            if (request == null) return;
            String[] parts = request.split(" ");
            String path = parts.length > 1 ? parts[1] : "/";
            String line;
            while ((line = in.readLine()) != null && !line.isEmpty()) { }
            if (path.equals("/stream")) {
                String header = "HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n";
                out.write(header.getBytes("UTF-8"));
                while (serverRunning && !client.isClosed()) {
                    byte[] frame;
                    synchronized (frameLock) { frame = latestJpeg; }
                    if (frame != null) {
                        out.write("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ".getBytes("UTF-8"));
                        out.write(Integer.toString(frame.length).getBytes("UTF-8"));
                        out.write("\r\n\r\n".getBytes("UTF-8"));
                        out.write(frame);
                        out.write("\r\n".getBytes("UTF-8"));
                        out.flush();
                    }
                    Thread.sleep(80);
                }
            } else {
                String html = "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'><style>html,body{margin:0;width:100%;height:100%;background:#000;overflow:hidden}img{width:100%;height:100%;object-fit:contain}</style></head><body><img src='/stream'></body></html>";
                byte[] body = html.getBytes("UTF-8");
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
                out.write(body);
                out.flush();
            }
        } catch (Exception ignored) { }
    }

    private String getLocalIpAddress() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (java.net.InetAddress address : Collections.list(ni.getInetAddresses())) {
                    if (!address.isLoopbackAddress() && address instanceof Inet4Address) {
                        return address.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) { }
        return "127.0.0.1";
    }

    private void stopCasting() {
        serverRunning = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) { }
        try { if (virtualDisplay != null) virtualDisplay.release(); } catch (Exception ignored) { }
        try { if (imageReader != null) imageReader.close(); } catch (Exception ignored) { }
        try { if (projection != null) projection.stop(); } catch (Exception ignored) { }
        virtualDisplay = null;
        imageReader = null;
        projection = null;
    }

    @Override
    protected void onDestroy() {
        stopCasting();
        super.onDestroy();
    }
}
