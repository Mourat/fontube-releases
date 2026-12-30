<p align="center"><img src="_icons/icon.svg" width="112" alt=""></p>
<h1 align="center">FonTube</h1>
<p align="center">YouTube et la musique sur votre téléphone Android : sans publicité, en arrière-plan et hors connexion.</p>

<p align="center"><b><a href="https://github.com/Mourat/fontube-releases/releases/latest">Télécharger la dernière version</a></b></p>

<div align="center">

[English](README.md) · [Русский](README.ru.md) · **Français**

</div>

<p align="center">
  <img src="docs/images/home.jpg" width="32%" alt="Accueil">
  <img src="docs/images/video.jpg" width="32%" alt="Une vidéo">
  <img src="docs/images/shorts.jpg" width="32%" alt="Shorts">
</p>

## Fonctions

### Regarder

- Accueil, Shorts, abonnements, recherche, commentaires et chapitres.
- Le son continue écran éteint. Les commandes sont sur l’écran de verrouillage.
- Une petite fenêtre par-dessus les autres applications. Vous pouvez la désactiver et ne garder que le son.
- Double appui pour avancer ou reculer, avec le pas de votre choix. Glissez le doigt le long de la barre pour plus de précision.
- SponsorBlock saute les passages sponsorisés dans les vidéos. D’autres spectateurs les ont signalés.
- Un appui long sur une vidéo la prépare en arrière-plan. Elle démarre ensuite aussitôt.
- Les liens YouTube peuvent s’ouvrir dans l’application.

### Musique

- Une section à part : chansons, albums, artistes, mix et playlists. Aucun abonnement n’est nécessaire.
- Le clip peut passer derrière la chanson à la place de la pochette.
- L’application écoute la musique autour de vous et trouve la chanson.
- Vos playlists de musique sont conservées dans votre compte.

### Hors connexion

- Téléchargez des vidéos et des playlists de musique en Wi-Fi, puis lisez-les sans internet.
- Les sous-titres et la voix off russe sont dans le fichier, sur des pistes séparées. Les autres lecteurs les voient aussi.

### Sur le téléviseur

- Envoyez une vidéo vers un téléviseur avec YouTube ou Google Cast, jusqu’en 4K.
- Avec Google Cast, la voix off de Yandex passe aussi sur le téléviseur.

### Voix off

- Voix off de Yandex : une vidéo dans une autre langue reçoit une voix en russe, en anglais ou en kazakh. Vous choisissez les deux langues sous la vidéo. Les voix naturelles n’existent qu’en russe. Le volume de la voix et celui de l’original se règlent séparément.
- S’il n’y a pas encore de traduction, le programme la commande. Une fois connecté à Yandex, vous avez aussi accès aux voix naturelles.

### Votre compte

- Connexion par code : vos recommandations, abonnements, historique et playlists. Le programme ne voit pas votre mot de passe.
- Sans compte, les abonnements, l’historique et les playlists restent sur le téléphone.

## Captures d’écran

<p align="center">
  <img src="docs/images/music.jpg" width="32%" alt="Musique">
  <img src="docs/images/song.jpg" width="32%" alt="Le lecteur de musique">
</p>

<sub>Les vidéos, les chaînes et les chansons des captures sont inventées. Photos : [Unsplash](https://unsplash.com), via [Lorem Picsum](https://picsum.photos).</sub>

## Installation

Il faut Android 8 ou plus récent. Ouvrez la [dernière version](https://github.com/Mourat/fontube-releases/releases/latest) sur le téléphone, téléchargez `FonTube-*.apk` et ouvrez-le. Android demande une seule fois d’autoriser l’installation depuis cette source.

## Mises à jour

Ouvrez « À propos » dans les réglages et lancez la recherche de mises à jour. L’application télécharge la nouvelle version et l’installe.

## Une famille, trois écrans

Les trois programmes ont la même base et se ressemblent : on s’y retrouve tout de suite.

| Programme | Pour |
|---|---|
| [**DeskTube**](https://github.com/Mourat/desktube-releases/blob/main/README.fr.md) | Ordinateur : Windows, Linux, macOS |
| **FonTube** (vous êtes ici) | Téléphone Android |
| [**TiviTube**](https://github.com/Mourat/tivitube-releases/blob/main/README.fr.md) | Téléviseur et boîtier sous Android TV ou Google TV |

## Compiler le code source

Il faut Node.js, pnpm et le SDK Android. Les pages sont communes avec DeskTube, l’application Android se trouve dans `android/`.

```bash
pnpm install
pnpm run pack:android
cd android
./gradlew :app:assembleDebug
```

## Licence

FonTube est basé sur [FreeTube](https://github.com/FreeTubeApp/FreeTube) et distribué sous licence [AGPL-3.0](LICENSE). Le code source se trouve dans ce dépôt. Le programme n’a aucun lien avec YouTube, Google ou Yandex.
