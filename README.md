# Radio du Saint Coran — Arabie Saoudite

Site (GitHub Pages) : https://almeldawy.github.io/quranradio/

## Application Android (APK)
Téléchargement : https://github.com/almeldawy/quranradio/releases/latest/download/Radio-Coran.apk

- La radio continue de jouer écran éteint ou application en arrière-plan, avec une notification (bouton « Arrêter ») et les commandes de l'écran de verrouillage et du casque.
- Pendant un appel, le son se coupe puis le direct reprend ; il s'arrête si une autre application lance de la musique ou si le casque est débranché.
- L'APK est reconstruit à chaque modification du site (onglet Actions), testé automatiquement sur un téléphone Android virtuel, puis publié à la même adresse.
- Il faut une connexion Internet pour écouter le direct ; l'interface, elle, est incluse dans l'APK.

## Le poste (29/12/2026)
- Page en forme de poste de radio moderne : coque claire ou sombre, heure de La Mecque, molette de volume à tourner, couronne lumineuse.
- Minuterie : arrêt automatique après 15, 30 ou 60 minutes. Dans l'APK, elle fonctionne écran éteint.
- APK en plein écran ; l'écran reste allumé pendant l'écoute, sauf si une minuterie est réglée.
- Pour revenir à l'ancienne page : fichiers `*-avant-poste-moderne*` du dossier `original/`.

## Dossiers
- `apk/` et `.github/` : fabrication et test de l'APK (ne font pas partie du site).
- `apk/debug.keystore` : clé de signature. Ne pas la supprimer, sinon les mises à jour ne s'installeront plus par-dessus l'ancienne version.
- `original/` : copie des fichiers du site avant la mise à jour du 14/12/2026, pour pouvoir revenir en arrière.
- `fonts/` : polices Amiri et Inter (licence SIL OFL), pour ne plus dépendre de Google Fonts.
