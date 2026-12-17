# MardexasPlugins

Eigenständig versionierte Java-25-Plugins für Mardexas. Jedes Modul unter
`plugins/` enthält POM, Manifest, Implementierung und Tests. Das Editor-SDK
ist eine `provided`-Abhängigkeit. Neue Module werden im Root-POM registriert.

## Markdown-Aufgaben 2.0

Nach der Aktivierung erscheint **Aufgaben** neben dem Dokument. Checkboxen an
der Zeile und in der Liste ändern den Status. Die Liste aktualisiert sich beim
Schreiben. **Zur Stelle** springt in den Text. Der Seitenbereich zeigt Abschnitte
und den Fortschritt eingerückter Unteraufgaben. Standardmäßig erscheinen offene
Aufgaben. Suche, Status- und Terminfilter lassen sich kombinieren. Die Option
für durchgestrichene erledigte Aufgaben betrifft die Anzeige.

- `[ ] Aufgabe` und `- [x] Aufgabe` sind portables Markdown.
- **Als Aufgabe** oder `Ctrl+Shift+J` wandelt den Absatz oder markierte Absätze
  um. Auf macOS entspricht `Ctrl` hier der Befehlstaste.
- `Ctrl+Shift+X` schaltet die Aufgabe in der Cursorzeile um.
- Enter setzt eine begonnene Aufgabenliste fort. Tab und Umschalt+Tab ändern die
  Ebene. Tabellen, Codeabsätze und Überschriften lässt das Plugin bei der
  Umwandlung aus.
- `@2026-12-17` setzt einen Termin. `#wichtig` markiert eine Priorität. Beides
  bleibt im Markdown und kann über die Seitenleiste gefiltert werden.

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

## Build und Paket

Markdown-Aufgaben 2.0 benötigt einen Mardexas-Host mit Plugin-API 2,
Vertragsrevision 3. Verwende den dazugehörigen Editor-Quellstand und dessen SDK.

```sh
mvn -f /path/to/RichMarkDownEditor/pom.xml -pl plugin-sdk -am install
mvn verify
```

Signiere die erzeugte JAR mit einem externen Ed25519-Schlüssel im PKCS#8-DER-Format.

```sh
bash scripts/package-plugin.sh plugins/markdown-tasks/manifest.json \
  plugins/markdown-tasks/target/markdown-tasks-2.0.0.jar \
  /path/to/publisher.pk8 markdown-tasks-2.0.0.mpx \
  /path/to/plugin-sdk.jar /path/to/gson.jar
```

Für die Installation in **Extras → Plugins verwalten** muss die bestehende
Herausgeberrichtlinie den Signaturschlüssel und die Manifestrechte freigeben.
Private Schlüssel gehören außerhalb des Projekts.

## Linux-Integrationstest

Der Editor-Host-Test signiert das Modul mit einem temporären Testschlüssel und
startet es in der Sandbox. Führe diesen Aufruf im Editor-Repository aus und
verwende absolute Pfade zum gebauten Plugin und zu seinem Manifest.

```sh
mvn -B -ntp -pl integration-demos -am \
  -Djacoco.skip=true -Dsurefire.failIfNoSpecifiedTests=false \
  -Dmardexas.sandbox.tests=true \
  -Dtest=PluginHostDemoTest#externalTaskPluginNavigatesEditsAndUndoesInSandbox \
  -Dmardexas.test.external.tasks.jar=/path/to/markdown-tasks-2.0.0.jar \
  -Dmardexas.test.external.tasks.manifest=/path/to/manifest.json package
```
