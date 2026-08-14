package ru.mpro.tracker;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.util.AttributeSet;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Interactive OpenStreetMap with local position history. */
public final class TrackerMapView extends WebView {
    private List<TrackerPoint> points = Collections.emptyList();
    private String lastSignature = "";

    public TrackerMapView(Context context) { super(context); init(); }
    public TrackerMapView(Context context, AttributeSet attrs) { super(context, attrs); init(); }

    @SuppressLint("SetJavaScriptEnabled")
    private void init() {
        setBackgroundColor(Color.rgb(232, 241, 235));
        setWebViewClient(new WebViewClient());
        WebSettings settings = getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        showEmpty();
    }

    public void setPoints(List<TrackerPoint> points) {
        String signature = points.isEmpty() ? "empty" : points.size() + ":" + points.get(0).id;
        if (signature.equals(lastSignature)) return;
        lastSignature = signature;
        this.points = new ArrayList<>(points);
        if (points.isEmpty()) showEmpty(); else showMap();
    }

    private void showEmpty() {
        loadDataWithBaseURL(null, "<html><body style='margin:0;background:#e8f1eb;font-family:sans-serif;display:flex;align-items:center;justify-content:center;height:100%;color:#46554c;text-align:center'><div>Карта появится после получения<br>координат телефона</div></body></html>", "text/html", "UTF-8", null);
    }

    private void showMap() {
        TrackerPoint latest = points.get(0);
        StringBuilder route = new StringBuilder("[");
        for (int i = points.size() - 1; i >= 0; i--) {
            TrackerPoint p = points.get(i);
            if (route.length() > 1) route.append(',');
            route.append(String.format(Locale.US, "[%.7f,%.7f]", p.latitude, p.longitude));
        }
        route.append(']');
        String html = "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no'>" +
                "<link rel='stylesheet' href='https://unpkg.com/leaflet@1.9.4/dist/leaflet.css'>" +
                "<style>html,body,#map{height:100%;margin:0}.leaflet-control-attribution{font-size:9px}</style></head>" +
                "<body><div id='map'></div><script src='https://unpkg.com/leaflet@1.9.4/dist/leaflet.js'></script><script>" +
                "const pts=" + route + ";const map=L.map('map',{zoomControl:true});" +
                "L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png',{maxZoom:19,attribution:'&copy; OpenStreetMap contributors'}).addTo(map);" +
                "if(pts.length>1){L.polyline(pts,{color:'#386a5a',weight:4}).addTo(map);map.fitBounds(pts,{padding:[30,30],maxZoom:17});}else map.setView(pts[0],17);" +
                String.format(Locale.US, "L.marker([%.7f,%.7f]).addTo(map).bindPopup('M Pro<br>%.6f, %.6f').openPopup();", latest.latitude, latest.longitude, latest.latitude, latest.longitude) +
                "</script></body></html>";
        loadDataWithBaseURL("https://www.openstreetmap.org/", html, "text/html", "UTF-8", null);
    }
}
