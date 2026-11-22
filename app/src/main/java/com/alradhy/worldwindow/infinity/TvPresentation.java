package com.alradhy.worldwindow.infinity;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import java.util.Locale;

/** Additive TV presentation settings shared by home, panels and playback. */
final class TvPresentation {
    static final String PREFS="infinity_tv_presentation_v1";
    static final int ENGLISH=0,ARABIC=1,BILINGUAL=2;
    private final SharedPreferences prefs;

    TvPresentation(Context context){
        prefs=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE);
    }

    int language(){return Math.max(0,Math.min(BILINGUAL,prefs.getInt("language",BILINGUAL)));}
    boolean rtl(){return language()==ARABIC;}
    int scale(){return Math.max(100,Math.min(130,prefs.getInt("scale",100)));}
    boolean oled(){return prefs.getBoolean("oled",false);}
    boolean overscan(){return prefs.getBoolean("overscan",false);}
    void toggleOverscan(){prefs.edit().putBoolean("overscan",!overscan()).apply();}
    boolean autoDim(){return prefs.getBoolean("auto_dim",false);}
    void language(int value){prefs.edit().putInt("language",value).apply();}
    void scale(int value){prefs.edit().putInt("scale",value).apply();}
    void toggleOled(){prefs.edit().putBoolean("oled",!oled()).apply();}
    void toggleAutoDim(){prefs.edit().putBoolean("auto_dim",!autoDim()).apply();}

    String choose(String english,String arabic){
        switch(language()){
            case ARABIC:return arabic;
            case BILINGUAL:return english.equals(arabic)?english:english+" / "+arabic;
            default:return english;
        }
    }

    static Context localized(Context base){
        TvPresentation settings=new TvPresentation(base);
        Locale locale=settings.rtl()?Locale.forLanguageTag("ar"):Locale.ENGLISH;
        Configuration configuration=new Configuration(base.getResources().getConfiguration());
        configuration.setLocale(locale);
        configuration.setLayoutDirection(locale);
        return base.createConfigurationContext(configuration);
    }
}
