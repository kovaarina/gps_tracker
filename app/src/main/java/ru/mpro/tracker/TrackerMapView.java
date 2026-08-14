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

/** Interactive OpenFreeMap map with local position history. */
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
                "<link rel='stylesheet' href='https://unpkg.com/maplibre-gl@5.6.1/dist/maplibre-gl.css'>" +
                "<style>html,body,#map{height:100%;margin:0}#status{position:absolute;z-index:2;inset:0;display:flex;align-items:center;justify-content:center;background:#e8f1eb;color:#46554c;font:15px sans-serif}.maplibregl-ctrl-attrib{font-size:9px}</style></head>" +
                "<body><div id='status'>Загрузка карты…</div><div id='map'></div>" +
                "<script src='https://unpkg.com/maplibre-gl@5.6.1/dist/maplibre-gl.js'></script><script>" +
                "const pts=" + route + ";const center=[pts[0][1],pts[0][0]];" +
                "const map=new maplibregl.Map({container:'map',style:'https://tiles.openfreemap.org/styles/liberty',center:center,zoom:17});" +
                "map.addControl(new maplibregl.NavigationControl({showCompass:false}),'top-left');" +
                "map.on('load',()=>{document.getElementById('status').style.display='none';" +
                "if(pts.length>1){const line=pts.map(p=>[p[1],p[0]]);map.addSource('route',{type:'geojson',data:{type:'Feature',geometry:{type:'LineString',coordinates:line}}});" +
                "map.addLayer({id:'route',type:'line',source:'route',paint:{'line-color':'#386a5a','line-width':4}});" +
                "const bounds=new maplibregl.LngLatBounds();line.forEach(p=>bounds.extend(p));map.fitBounds(bounds,{padding:30,maxZoom:17});}" +
                String.format(Locale.US, "new maplibregl.Marker({color:'#2f6f5e'}).setLngLat([%.7f,%.7f]).setPopup(new maplibregl.Popup({offset:24}).setHTML('M Pro<br>%.6f, %.6f')).addTo(map).togglePopup();", latest.longitude, latest.latitude, latest.latitude, latest.longitude) +
                "});setTimeout(()=>{const s=document.getElementById('status');if(s.style.display!=='none')s.textContent='Не удалось загрузить карту. Проверьте интернет.'},12000);" +
                "</script></body></html>";
        loadDataWithBaseURL("https://openfreemap.org/", html, "text/html", "UTF-8", null);
    }
}
