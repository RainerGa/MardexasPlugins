# Checkliste für die Plugin-Leiste und den KI-Editor

- [x] Screenshots, installierte Version, zentrale Richtlinie und Prozesswechsel prüfen.
- [x] Eine rechte Plugin-Leiste über die volle Fensterhöhe einrichten. Auswahl beim Dokumentwechsel erhalten und Fokus in der geteilten Ansicht auswerten.
- [x] Den flüchtigen Speicher im Host begrenzen, je Aktivierung isolieren, nach Prozesswechsel wiederverwenden und beim Schließen oder Deaktivieren leeren.
- [x] Chat und Entwurf pro Dokument wiederherstellen. Veraltete Aktionen und Freigaben verwerfen.
- [x] Chat, Gespräche und Vorlagen trennen. Schnellaktionen kompakt darstellen und die Eingabe erreichbar halten.
- [x] Gespräche und Vorlagen ohne Speicherfreigabe nutzen. Lokales Speichern nur bei erteiltem Recht anbieten.
- [x] Persönliche Freigaben für verifizierte installierte Pakete editierbar machen. Zentrale Vorgaben durchsetzen.
- [x] SDK, Broker, Editor und beide Plugins auf Vertragsrevision 11 abstimmen und dokumentieren.
- [x] SDK, Broker, Editor und Plugin-Tests abschließen.
- [x] Darstellung und Dokumentwechsel mit signierten Testpaketen prüfen. Die Leiste erreicht in klassischer Ansicht und im Ribbon die volle Höhe. Bei 360, 600 und 900 Pixeln Breite bleiben die Bedienelemente erreichbar. Bei doppelter Schriftgröße lässt sich die Vorlagenliste vertikal scrollen.
- [x] Mit zwei Dokumenten die Entwürfe wechseln, nach einem Prozessneustart wiederherstellen und die Vorlage erneut verwenden. Nach Vorlagen und Schnellaktionen steht der Cursor am Ende der Eingabe.
- [x] Beide Plugins zusammen in der Sandbox testen. Den lokalen Speicher und die Bearbeitung mehrerer Dokumente mit einem lokalen Testserver prüfen.
- [x] Compiler- und Qualitätsprüfungen abschließen.

## Prüfergebnisse unter Linux

- SDK 103 Tests bestanden. Broker 150 bestanden, zwei plattformspezifische Tests übersprungen.
- Editor 1.423 von 1.425 Tests bestanden. Ein Drucktest wurde ohne eingerichteten Drucker übersprungen. Der Sprachtest meldete fehlende Übersetzungen. Nach Ergänzung aller zehn Sprachpakete bestanden alle 189 gezielt wiederholten Editor-Tests einschließlich der Sprachtests.
- Die Registrierung von 64 und 100 Dokumenten wurde mit jeweils einem gemeinsamen Prozess geprüft. Der letzte gezielte Lauf nach der Compilerbereinigung bestand mit 11 Broker- und 36 Editor-Tests.
- KI-Editor 29 Tests und Markdown Tasks 12 Tests bestanden. Zehn Integrationstests mit signierten Testpaketen bestanden. Der Test mit einem echten Modellendpunkt blieb deaktiviert.
- Checkstyle und SpotBugs bestanden. Der Eclipse-Compiler prüfte Haupt- und Testquellen im Klassenpfad ohne Fehler. In den geänderten Zeilen des Vorhabens blieben keine Warnungen. Außerhalb dieser Änderungen bestehen Warnungen. Die Abdeckungsschwelle wurde im gezielten Prüflauf ausgesetzt.

## Einsatz

Der Host stellt pro Plugin-Aktivierung bis zu 8 MiB für höchstens 256 Schlüssel bereit. Die Sitzung endet beim Schließen des Fensters oder beim Deaktivieren. Eine Änderung der Freigaben startet aktive Instanzen neu und verwirft nach Bestätigung ungespeicherte Sitzungsdaten. Für die Nutzung werden ein Host mit Vertragsrevision 11 und ein entsprechend signiertes, freigegebenes Plugin-Paket benötigt.

## KI-Editor 2.2.0

- [x] Sieben Standardaktionen mit Symbolen und eigene Vorlagen als Textschaltflächen einbinden.
- [x] Eingabe und Sendeleiste im unteren Viertel anordnen. Verlauf und Ergebnisse chronologisch darstellen.
- [x] Vertragsrevision 12 in SDK, Broker und Renderer implementieren und dokumentieren.
- [x] Plugin-, Host- und Integrationstests sowie Qualitätsprüfungen abschließen.
- [x] Darstellung und Dokumentwechsel bei drei Skalierungen prüfen.
- [x] Signiertes Paket und Testeditor bereitstellen. Upgrade von 2.1.0 prüfen.

Die 30 Tests des KI-Editors, 12 Tests des Aufgaben-Plugins und 10 Integrationstests bestanden. Der optionale Test mit einem echten Modellendpunkt wurde übersprungen. Die gezielten Host-Tests, Checkstyle und SpotBugs bestanden. Der Eclipse-Compiler meldete für den KI-Editor keine Fehler oder Warnungen.

Die JavaFX-Fenstertests mit lokalem Testserver prüften Schriftgrößen von 100, 150 und 200 Prozent sowie Seitenleisten mit 360, 600 und 900 Pixeln Breite. Die Eingabe mit Sendeleiste belegte 226 von 903, 222 von 886 und 218 von 871 Pixeln. Bei geringer Breite sind die Schnellaktionen scrollbar. Entwürfe und Vorlagen blieben bei Dokumentwechsel und Prozesserneuerung verfügbar.

Der Linux-Testeditor öffnete ein Fenster mit einem separaten Profil. Die zentrale Richtlinie akzeptierte im getrennten Plugin-Speicher das signierte Update von 2.1.0 auf 2.2.0. Alle 27 Prüfsummen stimmten.
