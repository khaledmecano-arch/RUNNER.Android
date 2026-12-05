# RUNNER PLEVO — application Android indépendante

Cette base est une application Android séparée de PLEVO. Elle n'utilise ni compte PLEVO, ni API de connexion PLEVO, ni serveur R-Guardian.

## Fonctions intégrées dans cette première base

- Recherche et connexion BLE à la valise `RUNNER` (nom BLE ou adresse `D8:A9:8B:CF:0D:0A`).
- Service BLE FE20 et commandes FE22.
- Verrou BACK et verrou SIDE commandés séparément, avec lecture du masque d'état retourné par la valise.
- Pesée et calibrage avec les commandes FE22 déjà utilisées dans le contrôleur RUNNER.
- Lecture et écriture du code Morse à quatre chiffres.
- Bouton SAFE ZONE local, fondé sur le RSSI Bluetooth et un seuil initial estimé à 20 m.
- Ouverture de Google Maps avec la dernière position connue du téléphone.
- Écrans sombres et turquoise avec visuels RUNNER issus des ressources PLEVO 4.7.0 fournies dans cette conversation.

## Protocole FE22 documenté dans les sources PLEVO 4.7.0

Les commandes sont complétées à 17 octets puis encodées avec le contrôle XOR `Antilost` (paquet transmis de 18 octets).

| Action | Charge utile avant remplissage |
|---|---|
| Lire l'état des verrous | `01 03` |
| Régler BACK et SIDE | `01 <BACK:0/1> <SIDE:0/1>` |
| Démarrer la pesée | `02 00` |
| Lecture cyclique du poids | `02 01` |
| Calibrage | `02 02` |
| Lire le code Morse | `0B 00` |
| Écrire le code Morse | `0B 01 <chiffre1> <chiffre2> <chiffre3> <chiffre4>` |

Le masque d'état de verrou est interprété ainsi : 0 = aucun verrou, 1 = BACK, 2 = SIDE, 3 = BACK et SIDE. Les valeurs 128/129 sont traitées comme état non confirmé.

## Limites à connaître avant le test

1. Le seuil 20 m est une estimation RSSI, pas une mesure métrique garantie. Il faudra le régler avec des mesures réelles dans l'environnement de la valise.
2. Dans cette première version, la surveillance RSSI tourne tant que l'application reste active et que la connexion BLE est maintenue. La surveillance permanente après fermeture de l'application nécessitera un service Android de premier plan séparé.
3. Google Maps ouvre la dernière position connue du téléphone. Cela ne constitue pas un GPS embarqué dans la valise. Si la valise ne possède pas de GPS et de réseau autonomes, elle ne peut pas transmettre sa position après perte du Bluetooth.
4. Les commandes de verrou sont déduites des méthodes RUNNER du code PLEVO 4.7.0 et doivent être validées physiquement sur la valise firmware 30. L'application ne prétend pas qu'un verrou est fermé tant qu'elle n'a pas reçu un état correspondant.
5. Le code Morse est limité aux quatre valeurs numériques exposées par les méthodes PLEVO. Les significations de chaque chiffre dépendent du firmware de la valise.

## Compilation GitHub Actions

Le workflow `.github/workflows/android.yml` compile `:app:assembleDebug` avec Java 17 et Gradle 8.9. L'APK est publié dans l'artifact `RUNNER-PLEVO-APK`.

Package Android : `com.example.runner.plevo`.
