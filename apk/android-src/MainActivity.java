package fr.almeldawy.quranradio;

import android.graphics.Color;
import android.os.Bundle;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        // Lecteur Android (lecture en arrière-plan) : à enregistrer avant la création du pont
        registerPlugin(RadioPlugin.class);
        super.onCreate(savedInstanceState);
        // Barres d'Android aux couleurs de l'appli (brun du soir), icônes claires
        int nuit = Color.parseColor("#1c1410");
        getWindow().getDecorView().setBackgroundColor(nuit);
        getWindow().setStatusBarColor(nuit);
        getWindow().setNavigationBarColor(nuit);
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        c.setAppearanceLightStatusBars(false);
        c.setAppearanceLightNavigationBars(false);
    }
}
