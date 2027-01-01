# MardexasPlugins

Eigenständig versionierte Java-25-Plugins für Mardexas. Jedes Modul unter
`plugins/` enthält POM, Manifest, Implementierung und Tests. Das Editor-SDK
ist eine `provided`-Abhängigkeit. Neue Module werden im Root-POM registriert.

## Testabdeckung / Test coverage

| Plugin | Zeilen / Lines | Zweige / Branches |
| --- | ---: | ---: |
| Markdown-Aufgaben | **100,00 %** | 95,16 % |
| KI-Editor | **98,94 %** | 86,70 % |

JaCoCo misst jedes Plugin einzeln. Der Build verlangt jeweils mehr als 90 % Zeilenabdeckung. Die Integration verwendet ausschließlich [Mardexas 254d2b4](https://github.com/RainerGa/Mardexas/commit/254d2b42511f2ce3079715a6b5d0bbe3c861aa95). [Prüfberichte](https://github.com/RainerGa/MardexasPlugins/actions/workflows/verify.yml)

## Markdown-Aufgaben 2.2.3

Nach der Aktivierung erscheint **Aufgaben** neben dem Dokument. Checkboxen an
der Zeile und in der Liste ändern den Status. Die Liste aktualisiert sich beim
Schreiben. **Zur Stelle** springt in den Text. Der Seitenbereich zeigt Abschnitte
und den Fortschritt eingerückter Unteraufgaben. Standardmäßig erscheinen offene
Aufgaben. Suche, Status- und Terminfilter lassen sich kombinieren. Die Option
für durchgestrichene erledigte Aufgaben betrifft die Anzeige.

- In der Editoransicht erscheint das Kontrollkästchen anstelle des Markers.
  Die Datei behält `[ ] Aufgabe` oder `- [x] Aufgabe`. Deaktivierst du das Plugin,
  werden die Marker wieder sichtbar.
- **Als Aufgabe** oder `Ctrl+Shift+J` wandelt den Absatz oder markierte Absätze
  um. Auf macOS entspricht `Ctrl` hier der Befehlstaste.
- `Ctrl+Shift+X` schaltet die Aufgabe in der Cursorzeile um.
- Enter setzt eine begonnene Aufgabenliste fort. Tab und Umschalt+Tab ändern die
  Ebene.
- In Tabellen bleiben Tab, Umschalt+Tab und Enter für die Tabellennavigation
  verfügbar. Auch wenn eine Zelle mit `[ ]` oder `[x]` beginnt, bleibt der
  Marker dort Text. **Als Aufgabe** überspringt Tabellen, Codeabsätze und
  Überschriften auch dann, wenn du mehrere Absätze zusammen markierst.
- Wähle im Aufgabenbereich **Termin setzen** und im Kalender ein Datum.
  Ein erneuter Klick auf das Kalendersymbol ändert es. **Entfernen** löscht
  den Termin. Jede Änderung lässt sich mit `Ctrl+Z` zurücknehmen.
- Das Datum bleibt als `@2026-12-17` im Markdown. Das erste gültige Datum
  zählt. `#wichtig` markiert eine Priorität. Die Filter reagieren sofort.
  Wechselt die Aufgabe aus dem gewählten Zeitraum, findest du sie unter
  **Alle Termine**. Für abgeschlossene Aufgaben wähle den Status **Alle**.
- Die Terminbearbeitung gilt für das geöffnete, beschreibbare Dokument
  und Aufgabenabsätze mit bis zu 4096 UTF-16-Codeeinheiten einschließlich
  Absatzende und Termin. Öffne Projekttreffer zuerst im Editor.

Wähle unter **Extras → Plugins verwalten** einen Projektordner aus. Mit
**Projektordner** in der Aufgabenansicht werden seine Markdown-Dateien inklusive
Unterordnern durchsucht. Treffer öffnen die Datei in einem Editor-Tab.
**Ordner neu durchsuchen** liest den aktuellen Stand auf dem Datenträger.
Die Suche meldet Suchgrenzen und übersprungene Dateien. Sie läuft auf
Hosts mit sicherem Verzeichniszugriff. Dateien über 256 KiB, versteckte
Einträge und symbolische Links werden übersprungen.

Die Dokumentansicht hält einen sparsamen Index von Aufgaben und Überschriften.
Sie liest Änderungen absatzweise und verwendet pro Seite 30 Einträge und
maximal 256 Checkboxen im Umfeld des Cursors. Beim
Initialisieren gelten Grenzen von 16 Mi UTF-16-Codeeinheiten, 49.152 Absätzen
und rund 20.000 Indexeinträgen.

## KI-Editor 2.3.3

Der [KI-Editor](plugins/ai-editor/README.md) ermöglicht Chat-gesteuerte Bearbeitung
und Analyse bereits geöffneter Dokumente. Die Dokumentation beschreibt die
Einrichtung, freigegebene Befehle, zentrale Administratorrichtlinien und
Tokenbudgets.

## Build und Paket

Beide Plugins benötigen einen Mardexas-Host mit Plugin-API 2,
Vertragsrevision 13 für den KI-Editor und 11 für Markdown Tasks. Verwende den
dazugehörigen Editor-Quellstand und dessen SDK.
Baue das SDK 1.6.0 aus dem oben verlinkten Editorcommit. Die Integration
prüft ausschließlich diesen Quellstand.

```sh
mvn -f /path/to/RichMarkDownEditor/pom.xml -pl plugin-sdk -am install
mvn -DfailIfNoTests=true clean verify
```

JaCoCo prüft für jedes Plugin separat, ob die JUnit-Tests mehr als 90 %
der ausführbaren Zeilen erreichen. Unter `plugins/<name>/target/site/jacoco/index.html`
zeigt der Bericht auch die Zweigabdeckung. Die XML-Daten stehen im selben
Verzeichnis in `jacoco.xml`. GitHub Actions stellt die Berichte zusammen mit
den Surefire-Ergebnissen als `plugin-test-reports` bereit. Die Tests verwenden
Host-Doubles. Die Prüfung mit dem echten Host erfolgt im Integrationstest.

Bei neuen Fällen zuerst die vorhandenen Eingaben und Ergebnisprüfungen prüfen.
In `MarkdownTasksTest` deckt `deadlineTracksFiltersAndEditsOnlyTheSelectedTask`
auch ungültige Kalendertage und unvollständige Eingaben ab. Der Test prüft,
dass der Dokumenttext unverändert bleibt und kein Bearbeitungsschritt entsteht.
`AssistantTaskTest` prüft Auswahlgrenzen und Teilfreigaben. Für die Entfernung
einer Tabelle enthält der Vorschlag ausdrücklich `"table": null`. Die
Integrationstests prüfen die Übergabe an den Host mit den gebauten JARs.

Signiere die erzeugte JAR mit einem externen Ed25519-Schlüssel im PKCS#8-DER-Format.

```sh
bash scripts/package-plugin.sh plugins/markdown-tasks/manifest.json \
  plugins/markdown-tasks/target/markdown-tasks-2.2.3.jar \
  /path/to/publisher.pk8 markdown-tasks-2.2.3.mpx \
  /path/to/plugin-sdk.jar /path/to/gson.jar
```

Für die Installation in **Extras → Plugins verwalten** muss die bestehende
Herausgeberrichtlinie den Signaturschlüssel und die Manifestrechte freigeben.
Ohne zentrale Richtlinie kann der Benutzer diese Freigaben direkt in der
persönlichen Vertrauensverwaltung erteilen. Bei zentraler Verwaltung gilt die
systemweite Administratorrichtlinie.
Private Schlüssel gehören außerhalb des Projekts.

## Linux-Integrationstest

GitHub Actions testet beide Plugins mit dem festgelegten Mardexas-Quellstand
und dessen Rich-Text-Area-Submodul. Der Host signiert die JARs mit einem
temporären Testschlüssel und startet sie in der Sandbox. Die drei Tests prüfen
Navigation, Bearbeitung und Rückgängig in Markdown Tasks, die gemeinsame
Seitenleiste und Änderungen an mehreren Dokumenten über einen lokalen
HTTP-Testdienst. Das Artefakt `plugin-test-reports` enthält auch die
Surefire-Berichte des Hosts.

Für den lokalen Lauf benötigst du JDK 25, einen C-Compiler, Bubblewrap,
cgroup v2 und einen systemd-Benutzerdienst. Initialisiere das Submodul im
Editor-Repository und prüfe dort die Sandbox. Setze `PLUGINS` auf den
absoluten Pfad zur bereits gebauten Plugin-Sammlung.

```sh
git submodule update --init --recursive
bash packaging/check-linux-sandbox.sh
mvn -B -ntp -pl integration-demos -am -Dtest.forkCount=1 \
  -Djacoco.skip=true -Dsurefire.failIfNoSpecifiedTests=false \
  -Dmardexas.sandbox.tests=true \
  '-Dtest=PluginHostDemoTest#externalTaskPluginNavigatesEditsAndUndoesInSandbox+externalPluginsShareResizableSidebarWithIndependentTabs+externalAutomationPluginUsesBrokerAndChangesOpenDocumentsTogether' \
  "-Dmardexas.test.external.tasks.jar=$PLUGINS/plugins/markdown-tasks/target/markdown-tasks-2.2.3.jar" \
  "-Dmardexas.test.external.tasks.manifest=$PLUGINS/plugins/markdown-tasks/manifest.json" \
  "-Dmardexas.test.external.automation.jar=$PLUGINS/plugins/ai-editor/target/ai-editor-2.3.3.jar" \
  "-Dmardexas.test.external.automation.manifest=$PLUGINS/plugins/ai-editor/manifest.json" package
```

## Komponenten messen

Die beiden Messklassen unter `scripts/performance/` werden separat von
den Plugin-JARs kompiliert. Den Pfad zu den Messskripten des Editors als
`BENCH` und die Klassenpfade mit beiden Plugins, SDK und Gson als `BEFORE`
und `AFTER` setzen. `PROBES` enthält nur die kompilierten Messklassen.
Benötigt werden JDK 25, Python 3 und psutil.

```sh
javac -cp "$AFTER" -d "$PROBES" "$BENCH/performance/Probe.java" scripts/performance/*.java
python3 "$BENCH/benchmark-components.py" --before "$BEFORE" --after "$AFTER" \
  --probes "$PROBES" --output "$OUT" --case de.mardexas.tasks.TasksProbe:100 \
  --case de.mardexas.tasks.TasksProbe:10000 --case de.mardexas.ai.RequestProbe:1
```

Der Aufgabenindex verschiebt Zeilenpositionen und hält unveränderliche
Ansichten für frühere Revisionen gültig. Ändert sich die Struktur, werden
Gruppierung und Fortschritt neu bestimmt. Beim Projektscan werden nur
mögliche Aufgabenzeilen ausgeschnitten. Der KI-Editor ermittelt die
Nutzlastgröße und kodiert die Nachrichten mit denselben Escape-Regeln.
Der Test vergleicht jedes Byte mit der bisherigen Gson-Darstellung und
prüft die Grenze von 60.000 Bytes.

| Vorgang | CPU-Zeit vorher → nachher | Allokation vorher → nachher |
| --- | ---: | ---: |
| 10.000 Aufgaben, Änderung am Anfang und zurück, jeweils inklusive Aufgabenliste | 3.266 → 425 µs | 5.139 → 1.920 kB |
| 10.000 Aufgaben, Änderung in der Mitte und zurück | 1.971 → 209 µs | 3.459 → 1.120 kB |
| 100 Aufgaben, Änderung am Anfang und zurück | 108 → 80 µs | 58 → 19 kB |
| Projektscan im Speicher, 1.000 Zeilen mit 100 Aufgaben, nach dem großen Indexlauf | 702 → 196 µs | 355 → 59 kB |
| Größe einer strukturierten Anfrage | 481 → 27 µs | 542 → 0,08 kB |
| Kodierung einschließlich Base64 | 296 → 188 µs | 653 → 153 kB |

Verglichen wurden lokale Entwicklungsstände von Markdown-Aufgaben 2.1.0 und
KI-Editor 2.0.5 unter Linux mit JDK 25.0.5.1 und zwei JVM-sichtbaren CPUs.
Jeder Wert ist der Median der fünf Prozessmediane aus je 100 Vorgängen nach
30 Aufwärmschritten. 1 kB entspricht 1.000 Bytes. Die Messung enthält weder
Netzwerkzugriffe noch externe Dienste. Das Ziel von 70 % weniger CPU-Zeit
für Indexänderungen wird bei 100 Aufgaben am Anfang verfehlt. Bei der
Kodierung allein bleiben die Einsparungen unter dem CPU-Ziel von 50 %.

Die Wiederholungsmessung mit den finalen Plugin-Artefakten ergab bei
10.000 Aufgaben am Anfang 3.273 → 491 µs, in der Mitte 1.963 → 199 µs
und am Ende 370 → 59 µs CPU-Zeit. Beim Projektscan waren es 742 → 206 µs,
bei der Größenberechnung 419 → 28 µs und bei der Kodierung 302 → 173 µs.
Die Allokationen bestätigten die Einsparungen aus der ersten Messreihe.
Bei 100 Aufgaben am Anfang streute die CPU-Zeit (109 → 106 µs), während
sich die Allokation belastbar von 58.352 auf 19.424 Byte verringerte.
Die beiden oben genannten CPU-Ziele bleiben in diesen Fällen offen.

## Installation / Installation

Unter **Extras → Plugins verwalten → Plugins auf GitHub** den Katalog öffnen
oder die signierte MPX-Datei aus dem Release lokal auswählen. Den Schlüssel
und die Berechtigungen prüfen. Der Herausgeber ist `mardexas`.

Open **Tools → Manage plugins → Plugins on GitHub** or select the signed MPX
file locally. Review the publisher key and permissions before installation.

Ed25519 SHA-256 (X.509 DER)
`1fcb1876e18c34e5ddb0ceb09dd6b202cedc9556fbd92eb7baa1618c13909818`

## License

Copyright © 2026 Rainer Garbotz. GPL-3.0-or-later. See [LICENSE](LICENSE).

## Release

Run `mvn verify` with the matching editor SDK, then use
`python3 scripts/release.py v1.1.2 publisher.pk8 publisher.der plugin-sdk.jar gson.jar release`
with absolute paths to the external keys and dependencies. Upload all generated
assets together. Add a catalog.json with name and description to each new module.
