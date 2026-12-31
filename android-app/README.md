# Performance Lab — appli Android

Appli Capacitor qui embarque les pages publiées (accueil, Suivi, Live) et les met à jour sans nouvelle APK (`src/loader.js`, empreintes SHA-256).
Natif : Bluetooth multi-appareils (`BleHub`, `BleService`), GPS écran verrouillé (`GpsService`), enregistrement de fichiers (`NativeFilePlugin`). `shim/shim.js` relie Live à ces services.

Construction : automatique à chaque changement de ce dossier (onglet **Actions**, « Android (APK) »), artefact `performance-lab-apk`.
Installation : copier `app-release.apk` sur le téléphone et l'ouvrir, par-dessus la version installée (même clé de signature, données conservées).
Aucune donnée personnelle dans ce dossier : uniquement du code.
