/* TV adaptation of the upstream position chooser; MIT license retained. */
package local.mitv.diagnostics;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** D-pad navigable settings. Opening this activity is an explicit user action:
 * the click on the app icon is the overlay's on switch. */
public class MainActivity extends Activity {
    private SharedPreferences prefs;
    private LinearLayout box;
    private TextView status;
    @Override protected void onCreate(Bundle saved){super.onCreate(saved);prefs=getSharedPreferences(OverlayService.PREFS,MODE_PRIVATE);rebuild();}
    /** Every (re)entry starts the HUD; unloading the app from Recents is the off
     * switch handled by OverlayService.onTaskRemoved. */
    @Override protected void onResume(){
        super.onResume();
        if(!Settings.canDrawOverlays(this)){
            if(status!=null)status.setText("Сначала выдайте разрешение поверх других приложений. Оверлей включится сразу после выдачи.");
            return;
        }
        prefs.edit().putBoolean("enabled",true).apply();
        startForegroundService(new Intent(this,OverlayService.class));
    }
    private void rebuild(){
        ScrollView scroll=new ScrollView(this);box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(44,24,44,32);box.setBackgroundColor(Color.rgb(17,21,28));scroll.addView(box);setContentView(scroll);
        TextView title=new TextView(this);title.setText("TV Diagnostics");title.setTextColor(Color.WHITE);title.setTextSize(25);box.addView(title);
        status=new TextView(this);status.setTextColor(Color.LTGRAY);status.setTextSize(15);
        status.setText("Включение: открыть приложение. Выключение: выгрузить его из недавних — HUD и сборщик остановятся.\nNative-видео, HWC/XC и системные датчики. MEMC показывается для текущего PQ-профиля. Это панель наблюдения, параметры изображения не меняются.");box.addView(status);
        button("Показать оверлей",new Runnable(){public void run(){start();}}).requestFocus();
        button("Скрыть и остановить сборщик",new Runnable(){public void run(){prefs.edit().putBoolean("enabled",false).apply();stopService(new Intent(MainActivity.this,OverlayService.class));status.setText("Оверлей остановлен. Сборщик завершает восстановление диагностики.");}});
        button("Разрешение поверх других приложений",new Runnable(){public void run(){startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+getPackageName())));}});
        button("Вид: "+(prefs.getBoolean("compact",false)?"компактный":"полный"),new Runnable(){public void run(){prefs.edit().putBoolean("compact",!prefs.getBoolean("compact",false)).apply();refresh();}});
        String[] corners={"top_left","top_right","bottom_right","bottom_left"};String corner=prefs.getString("corner","top_left");
        button("Угол: "+corner,new Runnable(){public void run(){String[] a={"top_left","top_right","bottom_right","bottom_left"};String c=prefs.getString("corner","top_left");int n=0;for(int i=0;i<a.length;i++)if(a[i].equals(c))n=i;prefs.edit().putString("corner",a[(n+1)%a.length]).apply();refresh();}});
        button("Размер текста: "+prefs.getInt("size",14),new Runnable(){public void run(){int n=prefs.getInt("size",14);prefs.edit().putInt("size",n>=22?12:n+2).apply();refresh();}});
        button("Прозрачность окна: "+Math.round(prefs.getFloat("opacity",.8f)*100)+"%",new Runnable(){public void run(){float n=prefs.getFloat("opacity",.8f);prefs.edit().putFloat("opacity",n>=.79f?.4f:n+.1f).apply();refresh();}});
        button("Запись NDJSON/CSV: "+(prefs.getBoolean("record",false)?"включена":"выключена"),new Runnable(){public void run(){prefs.edit().putBoolean("record",!prefs.getBoolean("record",false)).apply();refresh();}});
        button("Автозапуск после загрузки: "+(prefs.getBoolean("autostart",false)?"включён":"выключен"),new Runnable(){public void run(){prefs.edit().putBoolean("autostart",!prefs.getBoolean("autostart",false)).apply();rebuild();}});
        button("Где находятся данные",new Runnable(){public void run(){status.setText("Последний образец: "+getFilesDir()+"/latest.json\nЗапись: telemetry.ndjson и telemetry.csv в той же папке. Открытое получение через root ADB; данные не публикуются в сети.");}});
        button("Вернуться к видео",new Runnable(){public void run(){finish();}});
    }
    private Button button(String text,final Runnable action){Button b=new Button(this);b.setText(text);b.setAllCaps(false);b.setTextSize(16);b.setFocusable(true);b.setOnClickListener(new View.OnClickListener(){public void onClick(View v){action.run();}});LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=6;box.addView(b,lp);return b;}
    private void start(){if(!Settings.canDrawOverlays(this)){status.setText("Сначала выдайте разрешение поверх других приложений.");return;}prefs.edit().putBoolean("enabled",true).apply();startForegroundService(new Intent(this,OverlayService.class));status.setText("Оверлей включён. Можно вернуться к видео.");}
    private void refresh(){if(prefs.getBoolean("enabled",false))startForegroundService(new Intent(this,OverlayService.class));rebuild();}
}
