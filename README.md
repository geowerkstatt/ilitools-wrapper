[![CI](https://github.com/geowerkstatt/ilitools-wrapper/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/geowerkstatt/ilitools-wrapper/actions/workflows/ci.yml)
[![Release](https://github.com/geowerkstatt/ilitools-wrapper/actions/workflows/release.yml/badge.svg)](https://github.com/geowerkstatt/ilitools-wrapper/actions/workflows/release.yml)
[![Latest Release](https://img.shields.io/github/v/release/geowerkstatt/ilitools-wrapper)](https://github.com/geowerkstatt/ilitools-wrapper/releases/latest)
[![License](https://img.shields.io/github/license/geowerkstatt/ilitools-wrapper)](https://github.com/geowerkstatt/ilitools-wrapper/blob/main/LICENSE)

# ilitools-wrapper

Der ilitools-wrapper stellt verschiedene INTERLIS Tools als gRPC-Server zur Verfügung.

## Anforderungen

Java 25 (LTS) oder neuer wird benötigt, um den `ilitools-wrapper` auszuführen.

Beim Starten der Anwendung mittels Gradle `run` Task und beim Erstellen des Docker Images werden automatisch die konfigurierten Versionen von ili2gpkg, ilivalidator und dem XTF-Diff-Tool heruntergeladen und konfiguriert.

## Konfiguration

| Umgebungsvariable | Default-Wert | Beschreibung |
| --- | --- | --- |
| `GRPC_PORT` | `5555` | Port des gRPC-Servers |
| `PROCESSING_DIR` | `processing` | Basis-Verzeichnis für temporäre Dateien während der Prozessierung |
| `PROCESSING_TIMEOUT_MINUTES` | `30` | Timeout in Minuten, nach dem eine Prozessierung abgebrochen wird. Kann auf `0` gesetzt werden, um das Timeout zu deaktivieren |
| `ILI2GPKG_HOME` | Aus Dockerfile oder Gradle `run` Task | Installationsverzeichnis von ili2gpkg, ein Unterordner pro angebotener Version |
| `ILI2GPKG_VERSION` | Aus Dockerfile oder gradle.properties | Voreinstellung der ili2gpkg-Version, wenn ein Request keine wählt (siehe [Werkzeug-Version wählen](#werkzeug-version-wählen)) |
| `ILIVALIDATOR_HOME` | Aus Dockerfile oder Gradle `run` Task | Installationsverzeichnis von ilivalidator, ein Unterordner pro angebotener Version |
| `ILIVALIDATOR_VERSION` | Aus Dockerfile oder gradle.properties | Voreinstellung der ilivalidator-Version, wenn ein Request keine wählt (siehe [Werkzeug-Version wählen](#werkzeug-version-wählen)) |
| `XTF_DIFF_HOME` | Aus Dockerfile oder Gradle `run` Task | Installationsverzeichnis des XTF-Diff-Tools, ein Unterordner pro Version |
| `XTF_DIFF_VERSION` | Aus Dockerfile oder gradle.properties | Version des XTF-Diff-Tools, die läuft (siehe [XtfDiff service](#xtfdiff-service)) |
| `ILITOOLS_PLUGINS_DIR` | nicht gesetzt | Verzeichnis mit einem Unterordner pro angebotenem Plugin. Ohne Angabe bietet das Deployment keine Plugins an (siehe [Plugins zuschalten](#plugins-zuschalten)) |
| `ILITOOLS_REPOSITORIES_DIR` | nicht gesetzt | Verzeichnis mit einem Unterordner pro angebotenem Modell-Repository. Ohne Angabe bietet das Deployment keine Repositories an (siehe [Angebotene Repositories](#angebotene-repositories)) |
| `MODELDIR_ALLOW_PRIVATE_NETWORKS` | `false` | Erlaubt `modelDirs`-URLs, die in nicht öffentliche Adressbereiche auflösen (siehe [Modell-Repositories und Profile](#modell-repositories-und-profile)) |

### Volume für den Ilitools-Cache

Der Ilitools-Cache liegt im Docker-Image im Volume `/var/cache/ilicache`. Damit der Cache auch beim Neuerstellen des Containers bestehen bleibt, sollte ein persistiertes Volume dazu verwendet werden. Das Verzeichnis muss für den Benutzer des Containers (UID `1234`) beschreibbar sein.

Für jede Prozessierung wird ein Session-Cache angelegt, in den der gemeinsame Cache kopiert wird. Deshalb wird ein Volume auf einem XFS-Dateisystem mit Reflinks (`reflink=1`, Standard seit xfsprogs 5.1) empfohlen. Mit einem Reflink kann die Kopie einer Datei schneller erstellt werden und es wird kein zusätzlicher Speicher belegt, bis sie verändert wird.

## Modell-Repositories und Profile

Die Services nehmen in der `info`-Nachricht zwei optionale Felder, mit denen die Auflösung der INTERLIS-Modelle und der Validierungs-Profile gesteuert wird; der `XtfDiffService` nimmt nur `modelDirs`. Die Werte werden unverändert an das Tool weitergegeben, nur ein [angebotenes Repository](#angebotene-repositories) ersetzt der Wrapper durch sein Verzeichnis:

| Feld | Tool-Argument | Beschreibung |
| --- | --- | --- |
| `modelDirs` | `--modeldir` | Geordnete Liste von Modell-Repositories, in Listenreihenfolge mit `;` zusammengefügt |
| `metaConfig` | `--metaConfig` | Meta-Konfiguration in der Form `ilidata:<DatasetId>`, vom Tool über die `modelDirs` aufgelöst |

Ohne Angabe gelten die Modell-Repositories `%ILI_FROM_DB;https://models.interlis.ch/` für ili2gpkg, sowie `https://models.interlis.ch/` für ilivalidator und das XTF-Diff-Tool. Dies ist sehr nahe am Standard-Verhalten der Tools, verwendet jedoch HTTPS für das Standard-Repository und ignoriert nicht vorhandene Ordner wie `%JAR_DIR/ilimodels` sowie Ordner, die im ilitools-wrapper keine Modelle beinhalten (z.B. `%XTF_DIR` oder `%ITF_DIR` ohne `models`- oder `repository`-Unterordner). Die Modelle werden damit über das Standard-Repository bzw. den `ILI_CACHE` aufgelöst.

Ein gesetztes `modelDirs` **ersetzt den Default des Tools vollständig**. Wer die Standard-Repositories weiterhin braucht, gibt sie explizit als Eintrag an (z.B. `https://models.interlis.ch/`).

**Die Reihenfolge ist die Auflösungsreihenfolge.** Das Tool durchsucht die Einträge von links nach rechts und nimmt den ersten Treffer. Ein früherer Eintrag verdrängt damit gleichnamige Modelle eines späteren, auch bei identischer Modell-Version und ohne Warnung; im Log steht die Herkunft (`lookup model <X> in repository <...>`). Einträge, deren Inhalt nicht aus einer geprüften Quelle stammt, gehören deshalb an das Ende der Liste, sonst können sie die Modelle der geprüften Repositories ersetzen.

Erlaubte Einträge:

- `http(s)`-URLs auf INTERLIS-Modell-Repositories
- die Platzhalter des jeweiligen Tools, die erst das Tool selbst expandiert, jeweils exakt oder mit einem relativen Unterpfad (etwa `%ITF_DIR/models`):
    - `%ITF_DIR` (`IlivalidatorService`): das Verzeichnis der Transferdatei, also das Session-Verzeichnis des Aufrufs. Mitgesendete Dateien liegen in eigenen Unterordnern: Modell-Dateien in `%ITF_DIR/models`, das entpackte Repository-Archiv in `%ITF_DIR/repository` (siehe die beiden folgenden Abschnitte).
    - `%XTF_DIR` (`Ili2gpkgService`): dasselbe Verzeichnis, mit denselben Unterordnern (`%XTF_DIR/models`, `%XTF_DIR/repository`). Abweichend von den übrigen Platzhaltern ersetzt der Wrapper `%XTF_DIR` selbst durch das Session-Verzeichnis, weil ili2gpkg Platzhalter nur als ganze Einträge erkennt und deshalb `%XTF_DIR` mit Unterverzeichnissen verwirft.
    - `%ILI_FROM_DB` (`Ili2gpkgService`): das im GeoPackage selbst abgelegte Modell. Nötig, sobald `modelDirs` gesetzt ist, weil dieser Eintrag sonst mit dem Tool-Default verloren geht.
- `%REPOSITORIES/<id>` (`IlivalidatorService` und `XtfDiffService`): ein Repository, das das Deployment anbietet. Diesen Platzhalter kennt das Tool nicht, der Wrapper ersetzt ihn durch das Verzeichnis des Repositorys (siehe [Angebotene Repositories](#angebotene-repositories)).

Das XTF-Diff-Tool kennt keine Platzhalter, es reicht `--modeldir` unverändert an die Modellverwaltung von ili2c weiter. Der `XtfDiffService` nimmt deshalb nur URLs und angebotene Repositories.

Ein Verzeichnis-Eintrag wird vom Tool nicht rekursiv gescannt (gemessen an ilivalidator 1.15.0): `%ITF_DIR` sieht die Unterordner nicht, jede Quelle ist nur über ihren eigenen Eintrag sichtbar, und genau das macht ihre Reihenfolge konfigurierbar.

Alles andere wird mit `INVALID_ARGUMENT` abgelehnt, bevor eine Datei entgegengenommen oder ein Tool-Prozess gestartet wird: lokale Pfade, andere Schemas wie `file:`, URLs mit Zugangsdaten, Einträge mit dem Trennzeichen `;`, der Platzhalter des jeweils anderen Tools, ein `%REPOSITORIES/<id>`, das das Deployment nicht anbietet, sowie Unterpfade, die das Verzeichnis verlassen könnten (leere Segmente, `.` oder `..`, Backslashes und Doppelpunkte). URLs, die in nicht öffentliche Adressbereiche auflösen (privat, Loopback, Link-Local, CGNAT, IPv6-ULA), werden ebenfalls abgelehnt; für Testumgebungen lässt sich das mit `MODELDIR_ALLOW_PRIVATE_NETWORKS=true` abschalten.

Ein URL-Eintrag ist damit per Definition ein öffentlich erreichbares Repository. Nicht publizierte Repositories werden stattdessen im Request mitgesendet oder vom Deployment angeboten.

`metaConfig` unterstützt bewusst nur die Form `ilidata:<DatasetId>`: Profile sind über die `ilidata.xml` des Repositorys indexiert, eine Datei-Form wird nicht angeboten. Dasselbe gilt für `validConfig` des `Ili2gpkgService`.

### Repository im Request mitsenden

Ein kundenspezifisches Repository muss nicht per URL erreichbar sein. Beide Services nehmen den Dateityp `REPOSITORY_ARCHIVE` an, ein ZIP des Repository-Verzeichnisses. Der Wrapper entpackt es in den Unterordner `repository/` des Session-Verzeichnisses und behält die Verzeichnisstruktur des Archivs. Der Repository-Index (`ilidata.xml`, `ilisite.xml`, `ilimodels.xml`) gehört deshalb auf die oberste Ebene des Archivs.

Referenziert wird das entpackte Repository über den Platzhalter mit Unterpfad und nicht über ein zusätzliches Feld: `%ITF_DIR/repository` beim `IlivalidatorService`, `%XTF_DIR/repository` beim `Ili2gpkgService`. Ein Profil daraus löst `metaConfig = ilidata:<DatasetId>` über die mitgesendete `ilidata.xml` auf, analog zum bisherigen ilicop-Verhalten mit gemountetem Repository.

**Der Inhalt des Archivs wird unverändert benutzt.** Beim Entpacken prüft der Wrapper Pfade und Grössen, nie die Bedeutung der Dateien. Ein Archiv kann deshalb Modelle definieren, über eine eigene `ilidata.xml` die konfigurierte Profil-Id neu belegen und damit zum Beispiel Prüfungen abschalten, und über eine `ilisite.xml` auf weitere Repositories verketten, die das Tool dann ebenfalls abfragt. Wer das Archiv zusammenstellt, bestimmt also mit, was das Validierungsresultat bedeutet. Inhalte aus nicht geprüfter Quelle, etwa aus einem Upload, gehören nicht in dieses Archiv, sondern als `MODEL_FILE` in den Request: Dessen Umbenennung schliesst genau diese Fähigkeiten aus (siehe [Einzelne Modell-Dateien mitsenden](#einzelne-modell-dateien-mitsenden)).

Pro Aufruf ist höchstens ein Archiv erlaubt. Beim Entpacken gilt:

| Fall | Verhalten |
| --- | --- |
| Eintragspfad zeigt aus dem Zielordner heraus (`..` oder absolut) | `INVALID_ARGUMENT` |
| Eintrag würde eine bereits entpackte Datei ersetzen | `INVALID_ARGUMENT` |
| mehr als 2000 Einträge | `INVALID_ARGUMENT` |
| mehr als 64 MB entpackt | `INVALID_ARGUMENT` |
| kein lesbares ZIP | `INVALID_ARGUMENT` |

Abgelehnt wird immer, bevor ein Tool-Prozess startet, und das Session-Verzeichnis wird auch im Fehlerfall gelöscht.

Die Inline-Route ist für kompakte Repositories gedacht; die Limits markieren die Eignungsgrenze. Grosse, insbesondere katalog-lastige Repositories gehören publiziert und per URL referenziert, dort lädt das Tool nur die benötigten Dateien und der `ILI_CACHE` greift, oder sie werden vom Deployment [angeboten](#angebotene-repositories) und ohne Download gelesen.

### Einzelne Modell-Dateien mitsenden

Beide Services nehmen den Dateityp `MODEL_FILE` an: einzelne `.ili`-Dateien, etwa die mitgelieferten Modelle einer Datenlieferung. Der Wrapper legt sie unter eigenem Namen (`fileN.ili`) in den Unterordner `models/` des Session-Verzeichnisses; sichtbar werden sie ausschliesslich über einen entsprechenden Eintrag in `modelDirs` (`%ITF_DIR/models` bzw. `%XTF_DIR/models`). Wer Modell-Dateien sendet, setzt also auch `modelDirs`; der Tool-Default kennt den Unterordner nicht. Der Dateiname eines Modells ist für die Auflösung irrelevant, das Tool scannt das Verzeichnis und parst die Dateien; der Contract braucht deshalb kein Namensfeld. Weil `models/` als ein Repository gescannt wird, lösen sich auch `IMPORTS` zwischen mitgesendeten Modellen dort auf; ein Import auf ein nicht mitgesendetes Modell wird über die übrigen `modelDirs`-Einträge aufgelöst.

Weil der Wrapper die Dateien selbst benennt, kann über diesen Weg kein Repository-Index (`ilidata.xml`, `ilisite.xml`, `ilimodels.xml`) eingeschleust werden: Der Inhalt wird als Modell geparst, nie als Index gelesen. Der Kanal eignet sich damit, anders als das Repository-Archiv, auch für Modelle aus nicht geprüfter Quelle, etwa aus einem Upload. Ein geliefertes Modell kann aber weiterhin ein gleichnamiges amtliches verdrängen oder eigene Prüfungen abschwächen; die Position von `%ITF_DIR/models` bzw. `%XTF_DIR/models` in `modelDirs` entscheidet die Präzedenz, ungeprüfter Inhalt gehört ans Ende der Liste.

Da jede Quelle ihren eigenen Unterordner hat, ist auch die Kombination mit einem Repository-Archiv vollständig priorisierbar, zum Beispiel `https://models.interlis.ch/;%ITF_DIR/repository;%ITF_DIR/models`: amtliche Repositories vor dem mitgesendeten Repository vor den Lieferanten-Modellen.

### Angebotene Repositories

Repositories, die viele Aufrufe brauchen und kein Aufruf verantwortet, etwa amtliche Modelle und Referenzdaten, bietet das Deployment aus einem Verzeichnis an (`ILITOOLS_REPOSITORIES_DIR`, siehe [Konfiguration](#konfiguration)). Das Verzeichnis enthält **einen Unterordner pro Repository**, dessen Name die Id ist, und darin das Repository, wie es sonst ein Webserver ausliefern würde. Wie das Plugin-Verzeichnis liest der Wrapper es bei jedem Request, ein neu abgelegtes Repository ist ohne Neustart verfügbar; der Contract kennt nur Ids, nie Pfade.

Ein Request adressiert ein Repository in `modelDirs` als `%REPOSITORIES/<id>`, beim `IlivalidatorService` und beim `XtfDiffService`. Der Wrapper gleicht die Id mit den angebotenen Unterordnern ab und ersetzt den Eintrag durch das Verzeichnis des Repositorys. Eine Id, die das Deployment nicht anbietet, lehnt er mit `INVALID_ARGUMENT` ab, bevor eine Datei entgegengenommen wird; die Meldung nennt die angebotenen Ids. Die Konvention `<name>@<version>` (etwa `dmav@0.1.1`) hält wie bei den Plugins fest, gegen welchen Stand eine Konfiguration geschrieben ist.

Das Tool liest ein angebotenes Repository direkt aus dem Verzeichnis, ohne Download und ohne Kopie in einen Cache. Jeder Lauf sieht damit den aktuellen Inhalt. Wer ihn nachführt, etwa Referenzdaten, ersetzt eine Datei atomar (schreiben, dann umbenennen), damit kein Lauf eine halb geschriebene liest.

Ein angebotenes Repository stammt aus dem Deployment und damit aus einer geprüften Quelle. Es steht deshalb vor mitgesendeten Modellen, zum Beispiel `https://models.interlis.ch/;%REPOSITORIES/dmav@0.1.1;%ITF_DIR/models`.

## Plugins zuschalten

Ein Plugin stellt benutzerdefinierte Funktionen bereit, die ein Modell in seinen Constraints aufrufen kann. Ohne das passende Plugin lässt sich ein solcher Constraint nicht auswerten.

**Die Services für ili2gpkg und ilivalidator** haben dafür das optionale Feld `pluginIds` in der `info`-Nachricht. Der Wrapper nimmt keine Jars im Request entgegen, sondern bietet an, was sein Plugin-Verzeichnis enthält (`ILITOOLS_PLUGINS_DIR`, siehe [Konfiguration](#konfiguration)). Das Verzeichnis enthält **einen Unterordner pro Plugin**, dessen Name die Id ist, und darin die Jar-Dateien des Plugins. Ein Unterordner ohne Jar gilt nicht als Plugin. Ob das Verzeichnis ins Image gebacken oder hineingemountet wird, ist eine Deployment-Entscheidung; der Contract kennt nur Ids.

Das Feld `pluginIds` der `info`-Nachricht wählt aus dieser Menge aus. Es heisst nach dem, was es trägt, und nicht nach der Tool-Option: `--plugins` nimmt einen einzelnen Ordner, den der Wrapper aus dieser Auswahl erst zusammenstellt.

| Fall | Verhalten |
| --- | --- |
| `pluginIds` leer | `--plugins` wird nicht gesetzt, es läuft kein Plugin |
| Id ist im Plugin-Verzeichnis vorhanden | Die Jars des Plugins werden ins Session-Verzeichnis kopiert und über `--plugins` geladen |
| Id ist nicht vorhanden, leer oder doppelt | `INVALID_ARGUMENT`, bevor eine Datei entgegengenommen wird |

Für die Jars im Plugin-Verzeichnis gilt die Regel des Werkzeugs: eine Zusatzfunktion muss das Java-Interface `ch.interlis.iox_j.validator.InterlisFunction` implementieren, **und der Name der Java-Klasse muss mit `IoxPlugin` enden** (dokumentiert in `docs/ilivalidator.html` der Distribution). Eine Klasse mit anderem Namen wird stillschweigend ignoriert und äussert sich als übersprungener Constraint, nicht als Fehler. Der Name der Jar-Datei ist dagegen irrelevant, gesucht wird nach Klassen.

Die Menge wird bei **jedem** Request aus dem Verzeichnis gelesen. Ein neu abgelegtes Plugin ist damit ohne Neustart des Dienstes wählbar. Werden mehrere Plugins gewählt, führt der Wrapper deren Jars in einem Verzeichnis zusammen, weil `--plugins` genau eines annimmt; tragen zwei gewählte Plugins eine Jar-Datei mit demselben Namen, wird der Request abgelehnt.

**Ein fehlendes Plugin fällt nicht auf.** Gemessen an ilivalidator 1.15.0: ruft ein `MANDATORY CONSTRAINT` eine Funktion auf, deren Plugin nicht geladen ist, überspringt das Tool den Constraint mit `Warning: ... is not yet implemented.` und **beendet den Lauf erfolgreich**. Eine Option, die das zum Fehler macht, gibt es nicht. Wer aus dem Validierungsresultat eine Freigabe ableitet, muss die Logs deshalb auf übersprungene Constraints prüfen; der Erfolg allein sagt nicht, dass alle Constraints ausgewertet wurden. Aus demselben Grund ist die Zeile `pluginFolder <...>` im Log kein Nachweis: sie erscheint bei jedem Lauf, auch ohne `--plugins`.

## Werkzeug-Version wählen

Der Wrapper bringt pro Werkzeug eine oder mehrere Versionen mit, je Version ein Unterordner von `{TOOL}_HOME` (etwa `/opt/ilivalidator/1.15.0`). Das optionale Feld `toolVersion` der `info`-Nachricht wählt eine davon. Ist das Feld leer, gilt die Voreinstellung aus `{TOOL}_VERSION`; eine Version, die das Deployment nicht anbietet, wird mit `INVALID_ARGUMENT` abgelehnt, bevor eine Datei entgegengenommen wird. Der `XtfDiffService` bietet keine Wahl an, bei ihm läuft immer die Version aus `XTF_DIFF_VERSION`.

Die Voreinstellung ist bewusst von der neusten Version entkoppelt: so lässt sich eine neue Version anbieten, ohne dass sie automatisch greift, etwa weil sie experimentell ist. Welche Version tatsächlich lief, steht im Log-Kopf des Werkzeugs (`ilivalidator-1.15.0-...`); eine Lieferung trägt den Nachweis also mit.

Die angebotene Menge bestimmt das Deployment: die Build-Argumente `ILI2GPKG_ADDITIONAL_VERSIONS` / `ILIVALIDATOR_ADDITIONAL_VERSIONS` (Leerzeichen- oder Komma-getrennt) des Docker-Images ergänzen die Voreinstellung; für die lokale Entwicklung entsprechen ihnen `ili2gpkgAdditionalVersions` / `ilivalidatorAdditionalVersions` (Komma- oder Leerzeichen-getrennt) in `gradle.properties`. Die Menge klein halten, etwa aktuell plus Vorgänger: die Request-Felder bilden auf die Optionen einer Version ab, und eine zu alte Version lehnt eine unbekannte Option nicht ab. Sie überspringt sie und liest deren Wert samt allen folgenden Argumenten als Datendateien (gemessen mit ilivalidator 1.14.4). Für Felder, die eine neuere Version voraussetzen, prüft der Wrapper die Version deshalb selbst (siehe [Referenzdaten](#referenzdaten)).

Eine Vorabversion, die `downloads.interlis.ch` noch nicht anbietet, liegt im Repository unter `vendor/ilivalidator/<version>/`, aufgebaut wie die Distribution (`ilivalidator-<version>.jar`, `libs/`, `docs/`), aber ohne `plugins/`: Jars in jenem Ordner lädt das Werkzeug bei jedem Lauf, unabhängig von `pluginIds`. Das `Dockerfile` kopiert sie zu den heruntergeladenen Versionen, Gradle bietet sie lokal nicht an. Eine Vorabversion gilt ohne Gewähr. Bietet der Wrapper das offizielle Release an, bleibt sie noch für einen Übergang und fällt in einem späteren Release weg; wer sie mit `toolVersion` wählt, stellt auf das Release oder eine neuere Vorabversion um. Derzeit liegt dort `1.15.1-INTERNAL-GEOWERKSTATT-SNAPSHOT`: ilivalidator aus dem Upstream-Commit [`19937ead`](https://github.com/claeis/ilivalidator/commit/19937eadcf7d46d2c5a8e637752ba7799d20f0e9) nach 1.15.0, mit `iox-ili-1.24.6-SNAPSHOT` aus Commit [`2807992c`](https://github.com/claeis/iox-ili/commit/2807992c45bb10d18f44ea4a882fc19f6dd1e4cb), darin [claeis/iox-ili#153](https://github.com/claeis/iox-ili/pull/153) für den DMAV-Constraint `GWRB05`. Für `scope` und `refMapping` gilt sie als 1.15.1. Das offizielle `1.15.1` wird inzwischen angeboten, sie ist also im Übergang. Daneben liegt `1.15.2-INTERNAL-GEOWERKSTATT-SNAPSHOT`, weil das offizielle 1.15.1 den Fix [claeis/ili2c#171](https://github.com/claeis/ili2c/pull/171) noch nicht enthält: ilivalidator aus Commit `572612d4` mit `ili2c-5.6.10-INTERNAL-GEOWERKSTATT-SNAPSHOT` aus Commit `ff22b7af`, das den Fix enthält, sonst mit den Bibliotheken von 1.15.1 (darunter `iox-ili-1.24.6`). Für `scope` und `refMapping` gilt sie als 1.15.2.

## Ili2gpkg service

Der `Ili2gpkgService` kapselt das Kommandozeilen-Tool `ili2gpkg`, das INTERLIS-Transferdateien und GeoPackage-Datenbanken ineinander umwandelt.
Der Service stellt eine einzige RPC-Methode bereit:

```proto
rpc Convert(stream ConvertRequest) returns (stream ConvertResponse)
```

### Ablauf einer Anfrage

Die `ConvertRequest`-Nachrichten müssen in folgender Reihenfolge gesendet werden:

1. Genau eine `ConvertRequestInfo` zuerst. Sie definiert die auszuführende Operation und ihre Optionen.
2. Pro Eingabedatei:
    1. Ein `Ili2gpkgFileStart`, welcher den Dateityp definiert.
    2. Direkt anschliessend der jeweilige Dateiinhalt in einer oder mehreren `chunk`-Nachrichten.

Die maximale Grösse einer eingehenden Nachricht beträgt 100 MB.
Falls eine Datei grösser ist, muss sie auf mehrere Chunks aufgeteilt werden.

### Operationen und benötigte Dateien

Die Operation in der `info`-Nachricht bestimmt, welche Eingabedateien erwartet und welche Ausgabedatei erzeugt wird:

| Operation | Beschreibung | Benötigte Eingabedateien | Ausgabedatei |
| --- | --- | --- | --- |
| `OPERATION_SCHEMA_IMPORT` | Erzeugt das GeoPackage-Schema aus einem INTERLIS-Modell. Mit einem mitgesendeten `DB_FILE` wird das bestehende Schema ergänzt | `MODEL_FILE` (`.ili`), optional `DB_FILE` (`.gpkg`) | `DB_FILE` (`.gpkg`) |
| `OPERATION_IMPORT` | Importiert eine Transferdatei in ein GeoPackage. Mit `doSchemaImport` ist das `DB_FILE` optional, das GeoPackage-Schema wird dann wie beim Schema-Import erstellt | `TRANSFER_FILE` (`.xtf` oder `.itf`), `DB_FILE` (`.gpkg`, optional mit `doSchemaImport`) | `DB_FILE` (`.gpkg`) |
| `OPERATION_EXPORT` | Exportiert ein GeoPackage in eine Transferdatei | `DB_FILE` (`.gpkg`) | `TRANSFER_FILE` (`.xtf`, `.itf` oder `.gml`) |
| `OPERATION_UPDATE` | Aktualisiert die Daten in einem bestehenden GeoPackage aus der Transferdatei | `TRANSFER_FILE` (`.xtf` oder `.itf`), `DB_FILE` (`.gpkg`) | `DB_FILE` (`.gpkg`) |
| `OPERATION_VALIDATE` | Validiert die Daten in einem GeoPackage | `DB_FILE` (`.gpkg`) | Keine zusätzliche Datei |

Das Format der Datei(en) vom Typ `TRANSFER_FILE` ergibt sich aus der Option `transferFormat`.

Bei allen Operationen stehen zusätzlich die Felder `modelDirs` und `metaConfig` sowie der optionale Dateityp `REPOSITORY_ARCHIVE` zur Verfügung, siehe [Modell-Repositories und Profile](#modell-repositories-und-profile). Zusatzfunktionen aus Plugins lassen sich über `pluginIds` zuschalten, siehe [Plugins zuschalten](#plugins-zuschalten); ili2gpkg kann mit `OPERATION_VALIDATE` ebenfalls validieren und nimmt dieselbe Tool-Option.

| Feld | Beschreibung |
| --- | --- |
| `toolVersion` | Version des Werkzeugs für diesen Request. Leer bedeutet die Voreinstellung des Deployments (siehe [Werkzeug-Version wählen](#werkzeug-version-wählen)). Eine Version, die das Deployment nicht anbietet, wird mit `INVALID_ARGUMENT` abgelehnt, bevor eine Datei entgegengenommen wird. |
| `transferFormat` | Wählt das Transfer-Format für die Import, Update und Export-Operationen. Mögliche Optionen sind `XTF` (Standard), `ITF`, `GML` oder `GML_2_0`, die beiden GML-Formate werden nur beim Export unterstützt. |

Die weiteren Felder entsprechen jeweils der gleichnamigen [ili2gpkg-Option](https://github.com/claeis/ili2db/blob/master/docs/ili2db.rst#referenz).

### Ablauf der Antwort

Nachdem der Anfrage-Stream abgeschlossen ist, werden die Daten verarbeitet.
Nach der Verarbeitung antwortet der Server mit `ConvertResponse`-Nachrichten in folgender Reihenfolge:

1. Ein `StatusUpdate`, das angibt, ob die Verarbeitung erfolgreich war.
2. Die Log-Datei und XTF-Log-Datei des ili2gpkg-Prozesses, jeweils aufgeteilt in `fileStart` und einen oder mehrere `chunk`s.
3. Bei Erfolg wird zusätzlich die Ausgabedatei der Operation gesendet, ebenfalls aufgeteilt in `fileStart` und `chunk`s.

Bricht der Wrapper die Verarbeitung nach dem Timeout (`PROCESSING_TIMEOUT_MINUTES`) ab, endet der Aufruf stattdessen mit dem gRPC-Status `ABORTED`, ohne `StatusUpdate` und ohne Dateien.

## Ilivalidator service

Der `IlivalidatorService` kapselt das Kommandozeilen-Tool `ilivalidator`, das INTERLIS-Transferdateien gegen ihre Modelle validiert.
Der Service stellt eine einzige RPC-Methode bereit:

```proto
rpc Validate(stream ValidateRequest) returns (stream ValidateResponse)
```

### Ablauf einer Anfrage

Die `ValidateRequest`-Nachrichten müssen in folgender Reihenfolge gesendet werden:

1. Genau eine `ValidateRequestInfo` zuerst. Sie definiert die Validierungsoptionen.
2. Pro Eingabedatei:
    1. Ein `IlivalidatorFileStart`, welcher den Dateityp definiert.
    2. Direkt anschliessend der jeweilige Dateiinhalt in einer oder mehreren `chunk`-Nachrichten.

Erwartet wird genau eine Transferdatei, gesendet als `TRANSFER_FILE_XTF` oder `TRANSFER_FILE_ITF`, optional zusätzlich beliebig viele Modell-Dateien (`MODEL_FILE`, siehe [Einzelne Modell-Dateien mitsenden](#einzelne-modell-dateien-mitsenden)), ein `REPOSITORY_ARCHIVE`, eine Abbildungstabelle der Referenzdaten (`REF_MAPPING_FILE`) und beliebig viele Referenzdaten-Dateien (`REFERENCE_DATA_FILE`), beide siehe [Referenzdaten](#referenzdaten).

Der Transferdatei-Typ trägt das Format: Der Wrapper legt die Datei entsprechend als `fileN.xtf` bzw. `fileN.itf` ab, und die Unterscheidung existiert, weil das Tool nur bei der Endung `.itf` auf die INTERLIS-1-Semantik umschaltet (gemessen an ilivalidator 1.15.0: pro Tabelle eindeutige TIDs sind in ITF legal, scheitern aber unter einem `.xtf`-Namen). Eine INTERLIS-1-Lieferung sendet ihre Transferdatei deshalb als `TRANSFER_FILE_ITF`.

Die Modell-Repositories und das Validierungs-Profil werden über `modelDirs` und `metaConfig` gesteuert, siehe [Modell-Repositories und Profile](#modell-repositories-und-profile).

Die maximale Grösse einer eingehenden Nachricht beträgt 100 MB.
Falls eine Datei grösser ist, muss sie auf mehrere Chunks aufgeteilt werden.

### Validierungsoptionen

Die folgenden Optionen können in der `info`-Nachricht gesetzt und werden als Kommandozeilen-Argumente an `ilivalidator` weitergegeben:

| Option | ilivalidator-Argument |
| --- | --- |
| `forceTypeValidation` | `--forceTypeValidation` |
| `disableAreaValidation` | `--disableAreaValidation` |
| `disableConstraintValidation` | `--disableConstraintValidation` |
| `allObjectsAccessible` | `--allObjectsAccessible` |
| `multiplicityOff` | `--multiplicityOff` |
| `skipPolygonBuilding` | `--skipPolygonBuilding` |

Dazu kommen `modelDirs` und `metaConfig`, siehe [Modell-Repositories und Profile](#modell-repositories-und-profile), `refMapping` und `scope`, siehe [Referenzdaten](#referenzdaten), sowie `pluginIds`, siehe [Plugins zuschalten](#plugins-zuschalten).

| Feld | Beschreibung |
| --- | --- |
| `toolVersion` | Version des Werkzeugs für diesen Request. Leer bedeutet die Voreinstellung des Deployments (siehe [Werkzeug-Version wählen](#werkzeug-version-wählen)). Eine Version, die das Deployment nicht anbietet, wird mit `INVALID_ARGUMENT` abgelehnt, bevor eine Datei entgegengenommen wird. |

### Referenzdaten

Referenzdaten lädt ilivalidator zusätzlich zur Transferdatei, prüft sie aber selbst nicht, etwa die Gemeinde, auf die eine Lieferung verweist. Welche es lädt, bestimmt eine Abbildungstabelle im Modell `IliVRefData_V1_0` (im Werkzeug enthalten): Jeder Eintrag nennt einen Validierungsumfang und/oder ein Topic sowie die URIs der Referenzdaten. Zusätzlich oder stattdessen kann der Request Referenzdaten direkt als Dateien mitsenden (`REFERENCE_DATA_FILE`, siehe unten).

| Feld | ilivalidator-Argument | Beschreibung |
| --- | --- | --- |
| `refMapping` | `--refmapping` | Abbildungstabelle in der Form `ilidata:<DatasetId>`, vom Tool über die `modelDirs` aufgelöst. Ein Dateipfad wird mit `INVALID_ARGUMENT` abgelehnt, bevor eine Datei entgegengenommen wird; eine eigene Datei kommt als `REF_MAPPING_FILE` (siehe unten). |
| `scope` | `--scope` | Validierungsumfang dieses Requests, z.B. die BFS-Nummer der Gemeinde. Wählt die Einträge der Abbildungstabelle und steht Constraints als Laufzeitparameter `IliVRuntime_V1_0.Scope` zur Verfügung. |

Statt über `refMapping` kann die Abbildungstabelle auch im Request mitkommen, als Datei vom Typ `REF_MAPPING_FILE` (eine Transferdatei im Modell `IliVRefData_V1_0`). Der Wrapper legt sie unter eigenem Namen (`fileN.xtf`) im Session-Verzeichnis ab und übergibt ihren Pfad als `--refmapping`; die Referenzdaten, die sie nennt, löst das Tool wie gewohnt über die `modelDirs` auf, etwa `ilidata:<DatasetId>`. Erlaubt ist höchstens eine Datei und nur mit leerem `refMapping`. Beides zusammen lehnt der Wrapper mit `INVALID_ARGUMENT` ab, bevor der Inhalt der Datei entgegengenommen wird, eine zweite Datei, bevor das Tool startet.

Referenzdaten selbst, etwa ein Katalog, kommen als Dateien vom Typ `REFERENCE_DATA_FILE` (XTF; der Inhalt zählt, nicht die Endung, auch eine `.xml` wird so gelesen). Der Wrapper legt jede unter eigenem Namen (`fileN.xtf`) im Session-Verzeichnis ab und übergibt alle zusammen als `--refdata`. Erlaubt sind beliebig viele, auch neben einer Abbildungstabelle: das Tool lädt dann die Referenzdaten beider Quellen (gemessen mit 1.15.0). Welche Dateien es als Referenzdaten gelesen hat, steht im Text-Log, je mit einer Zeile `refDataFile <...>` und einer mit `fileVersion=<MD5 des Inhalts>`; über den Hash lässt sich eine mitgelieferte Datei dem Prüfresultat zuordnen, auch wenn der Pfad im Log ihren Wrapper-Namen trägt.

Beide Felder und die Dateitypen `REF_MAPPING_FILE` und `REFERENCE_DATA_FILE` gibt es erst ab ilivalidator 1.15.0. Läuft eine ältere Version, über `toolVersion` gewählt oder als Voreinstellung des Deployments, lehnt der Wrapper den Request mit `INVALID_ARGUMENT` ab: die Felder, bevor eine Datei entgegengenommen wird, die Datei, bevor ihr Inhalt entgegengenommen wird. Das Werkzeug selbst würde die Option nicht ablehnen, sondern überspringen und ihren Wert samt allen folgenden Argumenten als Datendateien lesen (gemessen mit 1.14.4). Referenzen in die Referenzdaten prüft das Werkzeug nur mit `allObjectsAccessible`.

Die Abbildungstabelle gehört in `refMapping`: Ein Schlüssel `refmapping` in der Meta-Konfiguration wirkt nicht (ilivalidator 1.15.0, gleiche Ursache wie [claeis/ilivalidator#458](https://github.com/claeis/ilivalidator/issues/458)).

Wie beim [mitgesendeten Repository](#repository-im-request-mitsenden) entscheidet der Inhalt mit, was ein Prüfresultat bedeutet: Abbildungstabelle und Referenzdaten kommen unverändert aus den Repositories oder dem Request, und die URIs in der Tabelle prüft der Wrapper nicht (sie dürfen auch lokale Pfade nennen). Eine Abbildungstabelle stammt deshalb aus einem geprüften Repository oder, als `REF_MAPPING_FILE`, von einem Client, der ihren Inhalt verantwortet, nie aus einem Upload. Eine `REFERENCE_DATA_FILE` dagegen nennt keine weiteren Quellen und darf auch aus einem Upload stammen. Gegen sie lösen sich die Referenzen der Lieferung aber auf: Ob ein mitgelieferter Katalog zählt, entscheidet, wer den Request zusammenstellt.

### Ablauf der Antwort

Nachdem der Anfrage-Stream abgeschlossen ist, werden die Daten validiert.
Nach der Verarbeitung antwortet der Server mit `ValidateResponse`-Nachrichten in folgender Reihenfolge:

1. Ein `StatusUpdate`, das angibt, ob die Validierung erfolgreich war (keine Validierungsfehler).
2. Die Text-Logdatei (`--log`) des ilivalidator-Prozesses, aufgeteilt in `fileStart` und einen oder mehrere `chunk`s.
3. Die XTF-Logdatei (`--xtflog`) mit den strukturierten Validierungsergebnissen, ebenfalls aufgeteilt in `fileStart` und `chunk`s.

Beide Logdateien werden auch im Fehlerfall zurückgegeben, da sie die eigentlichen Validierungsergebnisse enthalten. Bricht der Wrapper die Validierung nach dem Timeout (`PROCESSING_TIMEOUT_MINUTES`) ab, endet der Aufruf dagegen mit dem gRPC-Status `ABORTED`, ohne `StatusUpdate` und ohne Logdateien.

## XtfDiff service

Der `XtfDiffService` kapselt das [XTF-Diff-Tool](https://github.com/geowerkstatt/XTF-Diff-Tool), das die Änderungen zwischen zwei Ständen einer INTERLIS-Transferdatei auflistet.
Der Service stellt eine einzige RPC-Methode bereit:

```proto
rpc Diff(stream DiffRequest) returns (stream DiffResponse)
```

### Ablauf einer Anfrage

Die `DiffRequest`-Nachrichten müssen in folgender Reihenfolge gesendet werden:

1. Genau eine `DiffRequestInfo` zuerst. Sie trägt nur `modelDirs`, siehe [Modell-Repositories und Profile](#modell-repositories-und-profile).
2. Pro Eingabedatei:
    1. Ein `XtfDiffFileStart`, welcher den Dateityp definiert.
    2. Direkt anschliessend der jeweilige Dateiinhalt in einer oder mehreren `chunk`-Nachrichten.

Erwartet werden genau zwei Transferdateien: der alte Stand als `OLD_TRANSFER_FILE` und der neue als `NEW_TRANSFER_FILE`. Die Rolle bestimmt der Dateityp, nicht die Reihenfolge im Request. Ein Objekt, das nur im alten Stand vorkommt, gilt als gelöscht, eines nur im neuen als hinzugefügt. Fehlt ein Stand oder kommt einer doppelt, lehnt der Wrapper den Request mit `INVALID_ARGUMENT` ab, bevor das Tool startet.

Das Tool sucht die Modelle nur in `modelDirs`, nicht neben den Transferdateien. Modell-Dateien oder ein Repository-Archiv nimmt der Service deshalb nicht an; ein Modell, das kein öffentliches Repository führt, bietet das Deployment als [angebotenes Repository](#angebotene-repositories) an.

Die maximale Grösse einer eingehenden Nachricht beträgt 100 MB.
Falls eine Datei grösser ist, muss sie auf mehrere Chunks aufgeteilt werden.

### Was das Tool vergleicht

Gelesen im Quellcode des XTF-Diff-Tools 1.2.22:

- Beide Stände müssen dieselbe INTERLIS-Version und dieselben Modelle verwenden. Sonst scheitert das Tool, und den Grund nennt nur das Log (`XTF files use different INTERLIS versions` bzw. `XTF files use different INTERLIS models`).
- Das Tool ordnet die Objekte der beiden Stände über ihre OID einander zu und vergleicht deshalb nur Klassen und Assoziationen, die im Modell eine OID haben. Die übrigen überspringt es mit der Warnung `Class or Association "<Name>" has no stable OID.` im Log. Ein Modell ohne OID ergibt so ein leeres Diff, auch wenn sich die Daten unterscheiden.
- Beide Dateien liest das Tool vollständig in den Speicher.
- Für die Lagen (siehe [Ablauf der Antwort](#ablauf-der-antwort-2)) hält das Tool zusätzlich zu jeder Geometrie ein zweites WKT und ein Hex-WKB im Speicher, für die DMAV-Lieferung der Gemeinde Sauge je rund 4 MB.

### Ablauf der Antwort

Nachdem der Anfrage-Stream abgeschlossen ist, vergleicht das Tool die beiden Stände.
Danach antwortet der Server mit `DiffResponse`-Nachrichten in folgender Reihenfolge:

1. Ein `StatusUpdate`, das angibt, ob der Vergleich gelang.
2. Die Log-Datei (`--logfile`) des XTF-Diff-Tools, aufgeteilt in `fileStart` und einen oder mehrere `chunk`s.
3. Bei Erfolg das `DIFF_FILE` mit den Änderungen als JSON-Array, wie es die [OutputFileDescription.md](https://github.com/geowerkstatt/XTF-Diff-Tool/blob/main/OutputFileDescription.md) des Tools beschreibt, ebenfalls aufgeteilt in `fileStart` und `chunk`s.

Bricht der Wrapper den Vergleich nach dem Timeout (`PROCESSING_TIMEOUT_MINUTES`) ab, endet der Aufruf stattdessen mit dem gRPC-Status `ABORTED`, ohne `StatusUpdate` und ohne Dateien.

Der Wrapper ruft das Tool immer mit `--locations` und `--exact-locations` auf, damit ein Client die Änderungen auf einer Karte zeigen und in eine GIS-Datei schreiben kann. Jede Änderung trägt ihre Lage im alten und im neuen Stand, sofern es eine gibt, zweimal:

- angenähert als WKT nach OGC Simple Features in 2D (`oldLocation`, `newLocation`);
- exakt als ISO-WKB in 2D und Little Endian, geschrieben als Hex-String (`oldExactLocation`, `newExactLocation`), mit Bögen als `CIRCULARSTRING` und ungerundeten Koordinaten.

## Testen mit grpcurl

Der ilitools-wrapper stellt die verfügbaren Services und ihre Definitionen als [Reflection-Endpunkt](https://grpc.io/docs/guides/reflection/) zur Verfügung.

Die Services können z.B. mit grpcurl aufgelistet oder beschrieben werden:
```bash
grpcurl -plaintext localhost:5555 list
grpcurl -plaintext localhost:5555 describe
```

Grpcurl ist auch als docker-Anwendung verfügbar.
Dabei kann über `host.docker.internal` auf den lokalen Service zugegriffen werden:
```bash
docker run --rm fullstorydev/grpcurl -plaintext host.docker.internal:5555 list
```

## Entwicklung mit VS Code

### Tests über Gradle ausführen

Damit die Tests im Test Explorer über Gradle statt über den integrierten Java-Test-Runner laufen, muss das Testprofil `Delegate Test to Gradle` als Standard gesetzt werden.
Voraussetzung sind die Erweiterungen [Test Runner for Java](https://marketplace.visualstudio.com/items?itemName=vscjava.vscode-java-test) und [Gradle for Java](https://marketplace.visualstudio.com/items?itemName=vscjava.vscode-gradle).

1. Die Ansicht **Testing** öffnen.
2. Im Split-Button **Run tests** im Header oben in der Testing-Ansicht **Select Default Profile** wählen.
3. **Delegate Test to Gradle** als Standardprofil auswählen.

Das Standard-Profil muss einmalig ausgewählt werden und lässt sich derzeit nicht über `settings.json` konfigurieren.
