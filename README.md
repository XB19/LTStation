# LTStation — React / Spring Boot / PostgreSQL

Réécriture de la plateforme **Center** (ASP.NET MVC + SQL Server d'origine) et des logiciels **Station** et **CardMake**, avec :

- **frontend/** : React 18, TypeScript, Vite, Ant Design (interface en français) ; deux applications :
  - le Center (`/`) ;
  - le logiciel Station (`/station/`) ;
- **backend/** : Spring Boot 3 (Java 17), JDBC/JPA ; un seul serveur pour les deux applications ;
- **desktop/** : application de bureau Windows (Electron) qui ouvre le logiciel Station dans sa propre fenêtre ;
- **database/** : schéma PostgreSQL généré depuis la base SQL Server et outils de migration.

## Prérequis

- Java 17 (JDK) ;
- Node.js 18 ou plus récent ;
- PostgreSQL 14 ou plus récent ;
- Python 3 avec `psycopg` (et `pyodbc` pour migrer depuis SQL Server).

## Configuration

Copier `.env.example` en `.env` à la racine du projet (`LTStation-Center/`), puis le remplir.

Ce fichier contient des secrets : il est exclu de Git et n'est lu que localement par le backend et les scripts.

| Variable | Rôle |
|---|---|
| `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD` | Connexion PostgreSQL |
| `LICENSE_ENABLED` | Vérification de la licence (table `active_web`). Mettre `false` en développement. |
| `SUPERADMIN_USER`, `SUPERADMIN_PASSWORD` | Compte administrateur avec tous les droits. Il remplace les accès codés en dur de l'original. Laisser vide pour le désactiver. |
| `WECHAT_*`, `PUBLIC_URL` | Compte public / mini-programme / paiement WeChat |
| `EZVIZ_APP_KEY`, `EZVIZ_APP_SECRET` | Vidéosurveillance EZVIZ |

Les variables facultatives et leurs valeurs par défaut sont dans `backend/src/main/resources/application.yml` :
- `SERVER_PORT` (8080) ;
- `UPLOAD_DIR` (`./uploads`) ;
- `CORS_ORIGINS` ;
- `LEASE_MODE`.

## Base de données

```bash
cd database/tools
python apply_schema.py            # crée la base et applique le schéma (tables, compléments, vues)
python migrate_data.py Center     # copie les données depuis la base SQL Server « Center » (facultatif)
python seed_demo.py               # données de démonstration (facultatif ; --remove pour les retirer)
```

- `apply_schema.py --reset` supprime et recrée la base.
- `migrate_data.py` vide toutes les tables avant de recopier les données.

Les données de démonstration utilisent :
- la station « Station Démo Lomé » ;
- l'employé `demo` / `demo1234`.

## Développement

```bash
./dev-backend.sh                  # backend sur http://localhost:8080 (arrête l'instance déjà lancée)
cd frontend && npm install && npm run dev   # interface sur http://localhost:5173
```

Le serveur Vite redirige `/api` et `/img` vers le backend.

## Production

```bash
cd frontend && npm run build      # compile l'interface dans backend/src/main/resources/static
cd ../backend && ./mvnw package -DskipTests
java -jar target/*.jar            # un seul processus sert l'API et l'interface
```

Le fichier `.env` doit se trouver à côté du jar ou dans le dossier parent.

## Docker

PostgreSQL (bases `center` et `station`) et le serveur (site Center, logiciel Station dans le navigateur) :

```bash
python database/tools/docker_dump.py   # facultatif : copie des bases locales (database/docker/dumps/, hors git)
docker compose up -d --build           # Center : http://localhost:8080 — Station : http://localhost:8080/station/
docker compose logs -f app             # journal du serveur
docker compose down                    # arrêt (les données restent dans les volumes pgdata et appdata)
```

- Identifiants : fichier `.env` (passé au démarrage, jamais copié dans l'image). `DB_HOST` est remplacé par le service `db`.
- Premier démarrage : bases restaurées depuis `database/docker/dumps/*.sql` s'ils existent, sinon schémas vides
  (la station se configure alors avec l'assistant d'installation). Pour repartir de zéro : `docker compose down -v`.
- Réglages locaux de la station (`backend/station/`, clés des cartes) : montés dans le conteneur.
- Ports : `APP_PORT` (8080 par défaut) et `DOCKER_DB_PORT` (5433, pour ne pas gêner un PostgreSQL déjà installé) ;
  fuseau horaire : `TZ` (Africa/Lome par défaut).
- Le matériel (ports série, lecteurs de cartes, imprimante du poste) n'est pas accessible depuis un conteneur :
  sur le poste de la station, utiliser l'application de bureau.

## Logiciel Station (caisse)

Le logiciel Station reproduit l'application d'origine **Station SoftWare**, logiciel CardMake inclus. On y retrouve :
- la même fenêtre principale ;
- les mêmes menus et la même barre d'outils ;
- les mêmes fenêtres, avec les mêmes champs.

La disposition de chaque fenêtre est générée depuis les fichiers d'origine (`.resx` / `.cs`) par `database/tools/station/genlayout.py`. Le résultat se trouve dans `frontend/src/station/winforms/layouts/` et est dessiné par `WinForm.tsx`, en français.

Il fonctionne **sans aucun équipement** :
- les fonctions liées au matériel sont retirées : pompes, boîtiers, lecteur de cartes, jaugeurs, PSAM, clé secrète, menu Communication ;
- une vente se saisit en cliquant sur la tuile d'un pistolet ;
- une carte se lit en saisissant son numéro (bouton « Lire la carte ») ;
- le mot de passe de la carte (code PIN) est demandé pour payer ou débiter.

Il utilise le même serveur et la même base que le Center : tout ce qui est saisi en station est visible immédiatement dans le Center.

**Accès**
- Dans un navigateur : `http://<serveur>:8080/station/`.
- Avec l'application de bureau (voir ci-dessous).
- On se connecte avec l'identifiant et le mot de passe de la fiche employé, par exemple `demo` / `demo1234` pour la station de démonstration.

**Fenêtre principale**
- Menus : Paramètres système, Gestion de la station, Extensions, Utilisateurs, À propos.
- Barre d'outils : Prix, Impression, Création de carte, Mise à jour carte, Carte perdue, Remplacement, Solde, Transactions, Employés, Rapport de poste, Rapport journalier, Rapport mensuel, Journal des cartes, Points, Remises, Activité, Code PIN oublié, Droits, Annuler la clôture.
- Panneau de gauche : transactions des postes non clôturés, et totaux par employé.
- Onglets « Pistolets » (tuiles) et « Tableau des pistolets ».
- Barre d'état : poste en cours et employé connecté.

**Règles reprises de l'original**
- **Postes** : ils suivent les horaires configurés, avec un numéro AAAAMMJJNN. La clôture (« Rapport de poste ») écrit `duty_gun_info` et `duty_brand_sales` ; elle peut être annulée.
- **Index des pistolets** : chaque pistolet a un index cumulé (`volume_total`). Les rapports donnent l'index de début, l'index de fin et l'écart.
- **Profils de droits** : 24 droits, chacun correspondant à une fenêtre ou à un menu. Un employé sans profil a tous les droits.
- **Profils restreints** (ajoutés au démarrage s'ils manquent, voir `sw/form/Profil.java`) :
  - **Administrateur général** (`ADMIN_GENERAL`, ancien profil « Administrateur ») : tout le Center et toute l'application ; lui seul donne l'accès au Center et crée ou modifie les comptes administrateurs ;
  - **Administrateur application** (`ADMIN_APPLICATION`) : toute l'application, jamais le Center ; il ne peut ni cocher « Accès au Center », ni créer ou modifier un administrateur, ni changer les droits des profils d'administrateur ;
  - **Opérateur de saisie** : cartes employé (onglet « Carte employé » seulement), mise à jour, carte perdue, remplacement, solde en lecture, historique des cartes et des transactions, exports. Aucune recharge ni aucun mouvement de solde (retrait, transfert, remboursement) ;
  - **Consultation** : solde, historique des cartes, transactions, rapports et activité en lecture seule ; ni clôture, ni export, ni impression.
  - Le contrôle est fait par le serveur (fenêtres, boutons et appels au Center), pas seulement en masquant les boutons. Le mode est le mot `SAISIE` ou `CONSULTATION` dans `authority_mess.authority_content` ; les cases cochées du profil peuvent encore réduire ce qu'il voit.
- **Rapports** journalier et mensuel, avec « Clôture » (tables `daily_*` et `monthly_*`).

**Avant la première vente**
1. Prix : menu « Prix ».
2. Pistolets : Paramètres système > Configuration des pistolets.
3. Postes : Paramètres système > Gestion des postes.

Les cartes déjà émises doivent recevoir un code PIN (« Code PIN oublié » ou « Mise à jour carte ») avant de pouvoir payer.

### Application de bureau

Comme Station.exe d'origine, l'application démarre elle-même le serveur LTStation intégré (Java et serveur fournis),
ouvre le logiciel Station dans sa fenêtre et arrête le serveur à la fermeture.

```bash
# 1. interface et serveur
cd frontend && npm run build                       # copiée dans backend/src/main/resources/static
cd ../backend && ./mvnw package -Dmaven.test.skip=true
# 2. Java embarqué (desktop/build/runtime)
cd ../desktop
jlink --add-modules java.base,java.sql,java.naming,java.desktop,java.management,java.instrument,java.security.jgss,java.security.sasl,java.net.http,java.xml,java.logging,java.scripting,java.prefs,java.compiler,java.smartcardio,java.transaction.xa,jdk.unsupported,jdk.crypto.ec,jdk.crypto.cryptoki,jdk.localedata,jdk.charsets,jdk.zipfs,jdk.management,jdk.naming.dns,jdk.httpserver --strip-debug --no-man-pages --no-header-files --compress=2 --output build/runtime
# 3. application
npm install
npm start            # essai sans installation
npm run dist         # installateur Windows dans desktop/dist/ (raccourcis Bureau et menu Démarrer)
```

Au premier lancement, la page **Base de données** demande le serveur PostgreSQL ; ces réglages sont écrits dans
`%APPDATA%\LTStation Station\data\.env` (jamais dans l'installateur). Ce dossier contient aussi `station/`
(réglages `StationSoftware.properties`, impressions, exports) et `logs/server.log`. Le menu **Station** permet de
changer la base, d'ouvrir le journal ou le dossier des données, ou d'utiliser un serveur distant
(**Adresse du serveur…**).

L'application s'affiche partout sous le nom et le logo **LCT**. Les noms internes restent « LTStation Station » (dossiers
`%APPDATA%` et `%ProgramData%`, nom du programme) : les réglages, l'accès VPN et les clés des cartes des postes installés y sont rangés.

**Mise à jour.** Le bouton « Mise à jour » (page de connexion et fenêtre principale) cherche une nouvelle version dans les
publications GitHub, seulement quand on clique dessus. Mettre à jour le PC de la station avant les bureaux. Les postes en 1.4.0 ou
moins n'ont pas le bouton : une dernière installation à la main est nécessaire. Pour publier une version :

```bash
# 1. augmenter "version" dans desktop/package.json, puis commit et push
git tag v1.5.0 && git push origin v1.5.0     # 2. .github/workflows/publier.yml construit et publie l'installateur
```

La version publique ne contient ni clé, ni mot de passe, ni `mwrf32.dll` (pilote du fabricant) ; l'installateur garde celui déjà
présent sur le poste, ainsi que les journaux. Pour une première installation, utiliser le kit de `deploy/`.

**Diagnostic** (administrateurs) : Réglages système > Diagnostic montre les erreurs de tous les PC (table `erreur_poste`), expliquées en
français. « Lecteur de cartes de ce PC » contrôle le service Windows, les autorisations, les pilotes et les stratégies, et les compare
au dernier état où le lecteur fonctionnait (`station/lecteur-reference.json`) : une autorisation retirée apparaît avec sa date.

### Cartes en litres

Les cartes employé servent à donner des litres (pas de paiement) : `CARTES_EN_LITRES=1` (par défaut, dans `.env`).

- Le boîtier de la pompe retire « volume × prix » du solde : le **prix de chaque énergie est verrouillé à 1**
  (Réglage des prix, ajout d'une énergie, Center web et `ServerDeal/UpOilPrice`) ; les **prix spéciaux** sont refusés ;
- soldes, recharges et débits s'affichent en litres (Solde, tuile du pistolet, Transactions, Journal des cartes, exports) ;
- **coût de référence au litre** par énergie (colonne de Réglage des prix, table `reference_cost` de la base Station) :
  sert seulement au « Coût estimé (F) » des transactions et de leurs totaux, jamais aux cartes ni aux pompes ;
- un prix différent de 1 saisi avant le verrou est signalé à l'ouverture de Réglage des prix ;
- les prix reçus du Center sont ramenés à 1, et la tuile du pistolet prend toujours le prix le plus récent.

Réglages des boîtiers de pompe (`StationSoftware.properties`), à aligner sur le boîtier : la plupart des boîtiers
(francs CFA) utilisent `DigitsType=0` (trames à 6 chiffres), `MoneyFormat=0` et `PriceFormat=0` (sans décimales),
`VolumeFormat=2`. Un `DigitsType` erroné décale la trame de prix (prix fantaisiste sur le boîtier) ; un `MoneyFormat=2`
affiche 10 L comme « 1000 ». Après un changement, incrémenter `data_versions.ppu` (base Center) pour que la pompe
recharge son prix, et réinitialiser puis recharger les cartes chargées avec l'ancien réglage.

`CARTES_EN_LITRES=0` rend le fonctionnement d'origine (soldes en argent).

### Postes de bureau

Les utilisateurs (Administrateur, Opérateur de saisie, Consultation) peuvent travailler depuis leur bureau, avec leur propre
lecteur de cartes, sur la base de la station :

- chaque PC de bureau installe la même application, avec la case **Poste de bureau (sans équipements)** cochée
  (`POSTE_BUREAU=1` dans `.env`) : ni pompes, ni cuves, ni afficheurs, ni moteur de la station ; le poste s'enregistre
  seul au premier lancement ;
- les pistolets et les cuves y sont affichés en direct : le PC de la station écrit leur état toutes les 2 secondes dans la table
  `station_direct`, que les bureaux lisent (sans piloter aucun équipement) ;
- la base PostgreSQL de la station n'est accessible qu'à travers un VPN (Tailscale, adresses `100.64.0.0/10`), avec un
  compte dédié `ltstation_bureau` (droits de lecture et d'écriture, jamais propriétaire des tables) ;
- pourquoi pas le mode « serveur distant » : le lecteur de cartes est piloté par le serveur du poste, et un serveur ne
  garde qu'un employé connecté à la fois.

```bash
python deploy/build_kit_bureau.py   # kit des bureaux dans deploy/out/LTStation-Kit-Bureau (après build_kit.py)
```

Le kit contient `station/site-acces-bureaux.ps1` (une fois, sur le PC de la station : compte, `pg_hba.conf`, pare-feu)
et `INSTALLER-BUREAU.bat` (sur chaque PC de bureau). Voir `deploy/bureau/LISEZ-MOI-BUREAU.txt`.

## Contenu porté

Toutes les entrées du menu web d'origine ont leur page.

**Comptes employé / administrateur**
- Plateforme, régions, villes et stations, activation, prix ;
- Appareils et cuves (sans fil et IC) ;
- Employés, remises, prix spéciaux ;
- Transactions, recharges, journaux, clients ;
- Rapports, synthèse des cartes, cartes M1 ;
- Factures, vidéosurveillance, publicité ;
- Flottes, achats ;
- Paiement par QR code.

**Comptes groupe** (communication sans fil)
- Paramètres de la plateforme ;
- Stations à boîtier, énergies, prix, cuves ;
- Liaison des boîtiers ;
- Données en temps réel et commandes à distance ;
- Transactions.

**Clients GPRS**
- Clients et zones ICCID ;
- Stations, énergies, pistolets, cuves avec barème CSV ;
- État et surveillance des pistolets ;
- Transactions et rapports.

Les commandes destinées aux équipements sont écrites dans les mêmes tables et au même format que l'original :
- `cmd_list` : A1 à A4 ;
- `gprscmd` : types 1 à 5.

## Différences voulues avec l'original

- **Accès codés en dur supprimés** (mots de passe « OITY », « BlueSky »…). Ils sont remplacés par le super-administrateur défini dans `.env`.
- **Contrôle de périmètre** : chaque API vérifie que les données demandées appartiennent bien au compte connecté.
- **Cartes Baidu remplacées par OpenStreetMap** (Leaflet).
- **Corrections de bugs de l'original** :
  - alerte d'eau ;
  - date d'expiration ;
  - date des statistiques GPRS ;
  - trimestres ;
  - enregistrement des cuves GPRS ;
  - rôle des clients GPRS ;
  - surveillance GPRS limitée au compte.
- **Menu « fournisseur de produits chimiques » (27–33) non porté** : il n'a pas de pages dans l'original.

## Reste à faire

- **CardMake (ICBoxCard)** : les 28 fenêtres sont portées (`sw/cardmake`) et s'ouvrent par `/station/?cardmake=1` ou le menu
  *Station > CardMake* de l'application de bureau. Écriture réelle des cartes, envoi de SMS et remplacement des clés restent à essayer sur site.
- **Services reconstruits** : `ExtendUpdate/*` et `Station/*` n'existaient pas dans le serveur fourni. Ils sont refaits à partir
  des clients et leurs règles sont à valider avec de vraies données (`ExtendCardController`, `ExtendReportController`, `StationCenterController`).
  Aucun écran de Center ne crée encore les clients à crédit ni leurs relevés (`personal_credit`, `personal_credit_bill`).
- **Appareils côté Center** : `/ICAir/ICCommunication`, `/ICAir/BLSDeviceCommunication` et `/GPRS/Heartbeat` sont portés
  (package `icair`) et testés avec des trames simulées, pas encore avec de vrais boîtiers.
  Le programme des boîtiers (`123.bin`, `atomizer.bin`) n'est pas dans les sources : à déposer dans `AIR_PROGRAM_DIR`.
  Les remboursements WeChat des commandes scan-pay sont marqués mais pas émis.
- **API sans client connu** : `EasyCardMake`, `Phone` et les pages mobiles `App` ne sont pas portées.
  Aucun logiciel fourni ne les appelle : à décider selon les applications réellement utilisées.
- **Lecteur Mifare** : `mwrf32.dll` est en 32 bits ; `desktop/build-mifare.sh` prépare la passerelle `mwrf-helper.exe`,
  que l'installateur embarque. Chargement de la DLL vérifié, lecture et écriture de cartes à essayer sur site.
- **Matériel** : tout le code existe, mais rien n'a encore été essayé avec de vrais appareils.
- **Données réelles** : importer les sauvegardes SQL Server (`migrate_data.py`, `station_db.py migrate`) et les vérifier.
  Les deux imports traduisent ensuite les tables de référence chinoises (`translate_reference.py`, `fr_reference.json`) ;
  sur une base déjà en place, lancer `python database/tools/translate_reference.py`.
- **Docker** : fichiers prêts, jamais lancés.
- **Application de bureau** : installateur à signer, icône LTStation.
- **Logiciel Station** :
  - les menus qui, dans l'original, n'ont pas de fenêtre décrite dans les ressources n'ont pas été refaits :
    gestion des véhicules (Car User Manager) et contrôle des véhicules (Car Check) ;
  - `BoxScreen` V1 reste sans logique (l'original ne l'ouvre jamais, seule `BoxScreenV2` sert).
- **Sécurité** : la clé AES Station ↔ Center est écrite dans `LegacyAes` et déjà publiée ; à changer des deux côtés.
- **Interfaces mobiles et WeChat** :
  - mini-programme ;
  - wxJoyFuelingOfficial ;
  - notifications de paiement WeChat.
