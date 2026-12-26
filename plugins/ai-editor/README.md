# KI-Editor / AI Editor 2.0.5

Das Plugin erweitert Mardexas um einen dokumentbezogenen Assistenten. Es benötigt
Plugin-API 2, Vertragsrevision 10.

## Einrichtung und Bedienung

1. Signiertes `.mpx`-Paket in **Extras → Plugins verwalten** installieren und aktivieren.
   Die persönliche Vertrauensverwaltung gilt bei fehlender zentraler Richtlinie.
2. **KI-Editor öffnen** im Plugin-Menü oder der Befehlssuche wählen.
   **Modell verbinden** öffnet die vertrauenswürdige Host-Konfiguration. Profilname,
   vollständige Chat-Completions-URL und Modell-ID angeben, beispielsweise
   `http://127.0.0.1:1234/v1/chat/completions`. Ein optionaler Bearer-Token ist bei HTTPS
   und Loopback-HTTP möglich; private IPv4-LAN-Adressen über HTTP erfordern einen leeren Token.
   Bei **Verfügbare Modelle suchen** wird der zugehörige `/models`-Endpunkt abgefragt,
   sofern dessen Zugriff erlaubt ist. Die Modell-ID kann jederzeit manuell eingegeben werden.
3. **Verbindung testen** sendet eine kurze JSON-Testanfrage ohne Dokumentdaten.
   Über **Modelleinstellungen** können Profile erstellt, bearbeitet, aktiviert und gelöscht
   werden. Profile und Zugangsschlüssel verbleiben im brokerseitigen Benutzerprofil.
   Eine zentrale Richtlinie muss den jeweiligen Endpunkt und `net.http.async` erlauben.
   Ein Profilwechsel invalidiert laufende Antworten und offene Änderungsvorschläge, auch bei gleicher Modell-ID.
   Die Verbindungsprüfung erwartet eine gültige strukturierte Testantwort. Unterstützt der Anbieter das JSON-Schema nicht, wird der kompatible JSON-Modus für dieses Profil verwendet.
4. Arbeitsbereich wählen und Auftrag eingeben. Enter sendet, Umschalt+Enter fügt einen
   Zeilenumbruch ein. Escape bricht einen laufenden Auftrag ab, wenn der Fokus im Chat liegt. Schnellaktionen stehen im Chat, Kontextmenü und der Befehlssuche bereit.
   Die Startansicht bietet responsive Aktionskarten mit Kurzbeschreibungen. Jede Aktion fügt
   einen aufgabenspezifischen, bearbeitbaren Auftrag zur Eingabe hinzu und fokussiert das Eingabefeld. Zusammenfassung
   und Strukturprüfung liefern eine Analyse im Chat; redaktionelle Aufgaben enthalten
   Vorgaben zum Erhalt der Fakten, Terminologie und Formatierung. Die Zielsprache wird oben neben den Modelleinstellungen gewählt und
   bleibt während des Gesprächs erhalten. Im Gespräch lassen sich die Schnellaktionen
   erneut aufklappen.

## Arbeitsbereich und Änderungsfreigabe

- **Aktuelle Markierung** beschränkt Lese- und Änderungszugriffe auf den markierten Bereich.
- **Aktuelles Dokument** erlaubt Zugriff auf das aktive Dokument.
- **Ausgewählte Dokumente** erlaubt je geöffnetem Dokument die Rolle *Ausgeschlossen*,
  *Nur lesen* oder *Bearbeiten*. Die Auswahl gilt auch fensterübergreifend.
- **Alle geöffneten Dokumente** erfordert eine Bestätigung pro Auftrag. Schreibgeschützte
  Dokumente können als Quellen dienen.
- Standardmäßig werden vorbereitete Änderungen als Vorschlag angezeigt. Akzeptierte
  Änderungen werden gemeinsam übernommen. Bis zu 32 einzelne Textersetzungen
  können individuell ausgewählt werden; größere und strukturelle Änderungssätze
  werden dokumentweise gruppiert. Die Vorschau zeigt einen begrenzten
  Text-/Markdown-Ausschnitt und Hinweise auf Änderungen von Formatierung und Eigenschaften.
- Im optionalen Direktmodus muss die Ausführung jedes Auftrags mit den aufgeführten
  Zieldokumenten ausdrücklich bestätigt werden. Native Befehle brauchen weiterhin eine
  gesonderte Bestätigung.
- Wird eine beteiligte Quelle oder ein Ziel zwischen Vorschlag und Übernahme geändert oder
  geschlossen, weist der Host die Transaktion zurück. **Erneut prüfen** startet eine neue
  Prüfung. **Rückgängig** nimmt die letzte gemeinsame Änderung revisionsgebunden zurück.

## Verlauf und Auftragsvorlagen

Unter **Verlauf und Vorlagen** können Gespräche der laufenden Plugin-Prozesssitzung erneut geöffnet
und durchsucht werden. Bei der regelmäßigen Erneuerung des isolierten Prozesses
verfallen ungespeicherte Gespräche und ausstehende Freigaben; eine aktuelle Eingabe
kann erneut gesendet werden. Mit dem optionalen Recht `settings` kann ein Chat ausdrücklich
lokal gespeichert oder gelöscht werden. Auftragsvorlagen werden mit einem eigenen Namen aus dem Eingabefeld
angelegt und zur Wiederverwendung geladen. Vor Überschreiben und Löschen ist eine Bestätigung erforderlich. Mit der optionalen Freigabe `ui.dialogs` erscheint ein modaler Sicherheitsdialog, andernfalls eine Bestätigung im Chat. Beide Listen unterstützen Suche und Seiten mit jeweils 40 Einträgen. Der lokal verfügbare Speicher ist begrenzt.
Gespeicherte Gespräche enthalten Nachrichten, keine Zugangsschlüssel oder ausführbare
Änderungssätze. Beim Wiederöffnen wird der Dokumentkontext neu gewählt.

## Funktionen

- „Wandle alle H2 in H1 um.“ Die Umwandlung erfolgt lokal mit nativen
  Absatzformaten. Der Dokumenttext wird dafür nicht an das Modell übertragen.
- „Ersetze überall ABC durch XYZ.“ Der Editor führt die Literalsuche und
  Ersetzung lokal aus.
- „Formuliere die Markierung klarer.“ Der Chat liest gezielt Textausschnitte
  und übernimmt überprüfte Ersetzungen. Der voreingestellte Arbeitsbereich ist bei vorhandener Markierung
  die Markierung; sonst das aktuelle Dokument.
- „Finde Logikfehler in A und B.“ Der Chat kann relevante Abschnitte ausdrücklich ausgewählter
  Dokumente lesen und Befunde mit anklickbaren Fundstellen verknüpfen.
- „Überarbeite A anhand von B.“ Die aktuellen, gegebenenfalls ungespeicherten
  Puffer aller geöffneten Dokumente derselben Instanz sind verwendbar, auch
  fensterübergreifend. Die Vorschau zeigt die vorgeschlagenen Änderungen; die ausgewählten Dokumentänderungen
  werden gemeinsam übernommen. Ändert sich eine beteiligte Quelle oder wird sie geschlossen,
  bleibt der gesamte Änderungssatz zurückgehalten. Über „Erneut prüfen“ wird der Auftrag mit dem aktuellen Dokumentbestand neu
  gestartet. Die letzte gemeinsame Änderung kann rückgängig
  gemacht werden, solange die geänderten Dokumente geöffnet und unverändert sind.
- Native dokumentbezogene Befehle einschließlich Speichern, Drucken, Formatierung,
  Tabellen und Textbausteinen können nach einer gesonderten Bestätigung ausgeführt werden. Übliche Dateiauswahlen und Bestätigungen bleiben wirksam. Dialoge
  werden vom Benutzer bedient. Direkte Dateilöschung einschließlich gespeicherter Vorlagen und Textbausteine
  sowie Plugin-Verwaltungsoperationen (Installation, Entfernung, Rechte und Vertrauen)
  sind gesperrt.

- Native Bearbeitung von Zeichenstilen, Links, Bildern, Blöcken, Feldern,
  Seiteneinstellungen, Metadaten und Annotationen sowie gezielte Inspektion
  der benötigten Format- und Objektdaten.
- Tabellen können lokal sortiert, transponiert, geteilt, verbunden und
  berechnet werden. Zeilen und Spalten können eingefügt, verschoben,
  dupliziert und entfernt werden; Zellen können geändert, geleert und
  ausgerichtet werden. Auch Kapitel lassen sich lokal verschieben. Mehrere
  native Aktionen pro Dokument können gemeinsam übernommen werden.
- Zoom, Kapitelfaltung, Filter und Gliederungstiefe
  sind über die Host-Befehle steuerbar. Sonderzeichen, Datum und Uhrzeit sowie
  gespeicherte Textbausteine (Name oder Kürzel) und Vorlagen (Name) können direkt
  lokal eingefügt werden.

Die Aufträge sind Beispiele. Für native Befehle ist der freigegebene Host-Katalog
maßgeblich. Eine Analyse verwendet ausschließlich bereits geöffnete Dokumente.

## Kontext und Tokenverbrauch

Die erste Anfrage enthält nur Titel und Daten der freigegebenen Dokumente, Dokumentkennung im Auftrag, Länge,
Markierung, Schreibschutz und Anweisung, gegebenenfalls eine kurze vorherige
Chatantwort. Suche, Struktur, lokale Ersetzung und Formatkonvertierung erlauben
Arbeit ohne Übertragung ganzer Dokumente. Nur ausdrücklich angeforderte Bereiche
werden gelesen, bis zu 8.000 UTF-16-Einheiten pro Bereich und 128.000 je Auftrag.
Identische Bereichsanfragen werden dedupliziert. Ein Bereich kann verkürzt werden, wenn das verbleibende Anfragebudget nicht ausreicht. Das Modell erhält dabei die tatsächlichen Koordinaten und einen Hinweis auf einen Checkpoint. Eine kurze vorherige Antwort kann bei unveränderten Dokumentrevisionen, Markierung, Arbeitsbereich und Modellprofil bei Folgeanfragen übermittelt werden. Durch kompakte Zwischenergebnisse kann das Modell frühere Textantworten aus dem
Kontext entfernen und bei Bedarf gezielt erneut lesen. Maximal 16 Modellanfragen pro Auftrag,
60.000 UTF-8-Bytes pro Anfrage und 4.096 Ausgabetokens pro Antwort begrenzen den
Verbrauch. Der Chat zeigt Laufzeit, gelesene Textzeichen und vom Anbieter gemeldete Ein- und
Ausgabetokens an. Größere Analysen können mehrere eingegrenzte Aufträge erfordern.

Dokumentausschnitte, Titel und Anweisungen werden an den ausgewählten Anbieter
übermittelt. Für vertrauliche Dokumente einen dafür freigegebenen Anbieter oder
einen lokalen Endpunkt verwenden. Ohne Netzwerkfreigabe kann kein Modell
aufgerufen werden.

## English

Install and enable the signed package using **Manage plugins**. Open the assistant
and choose **Modell verbinden** (Connect model). Name the profile, enter the full
OpenAI-compatible Chat Completions URL and the exact model ID. For example,
`http://127.0.0.1:1234/v1/chat/completions` is a local endpoint. HTTPS and loopback
HTTP support an optional bearer credential. Private IPv4 LAN HTTP requires an
empty credential. Model discovery queries the companion `/models` endpoint when
permitted. Manual entry remains available. The host stores named profiles and
credentials, and administrator policy governs both endpoints. **Verbindung testen**
sends a synthetic JSON request without document contents and checks the expected response. A changed endpoint or credential invalidates pending responses and proposals even when the model ID is unchanged.

Choose a selection, the current document, explicitly selected open documents
(with individual read/write roles), or all open documents (confirmation required).
Enter a prompt or choose a quick action. Enter submits, Shift+Enter inserts a newline. Escape cancels a running task when focus is in the chat.
The default review workflow prepares changes, displays bounded text/Markdown
excerpts and indicates formatting/attribute changes. Accept the desired document
changes, or discard the proposal. Direct editing requires a separate confirmation
for each task. Document commands require their own confirmation. The host verifies
all participating document revisions before atomic commit. Retry uses a fresh
context; collective undo is available while targets remain unchanged.

Conversations are available in memory during the plugin process session. Regular
runner recycling expires unsaved conversations and pending approvals. The current
draft can be submitted again after choosing the scope. The optional `settings`
grant allows explicit local saving and deletion of named chats and reusable prompts. Overwriting a prompt or deleting an entry requires confirmation. The optional `ui.dialogs` permission enables modal confirmation; otherwise confirmation appears in the chat. Search and paging support larger libraries.
Reopening a saved chat requires choosing its document context again. The provider
receives only task instructions, authorized metadata and requested data; read and
model-call budgets apply. Reads are shortened when needed to fit the next request, with actual coordinates and checkpoint guidance. Elapsed time and provider-reported tokens are displayed when available.
The plugin supports the existing native document-editing API, including text,
headings, paragraph formatting, tables, links, fields, page layout and metadata.

## Regression and performance checks / Regression und Performance

The mock-provider regression tests measure the normal submit path independently of
network latency. One workspace listing and one UI publication are needed per
submission (previously two each). An eight-range request over a 64,000-unit
document produces a bounded follow-up request instead of exceeding the 60,000-byte
limit. The tests also exercise profile changes, cancellation, storage failures,
confirmation and a library of 300 templates. These results describe local work
and protocol limits; provider latency and completion quality depend on the model.

Die Tests mit simuliertem Anbieter messen den normalen Sendevorgang unabhängig
von der Netzwerklatenz. Pro Auftrag erfolgen ein Dokumentlistenabruf und eine
UI-Publikation (zuvor jeweils zwei). Eine Anfrage über acht Bereiche eines
Dokuments mit 64.000 UTF-16-Einheiten erzeugt eine begrenzte Folgeanfrage innerhalb
des 60.000-Byte-Limits. Zusätzlich werden Profilwechsel, Abbruch, Speicherfehler,
Bestätigung und eine Bibliothek mit 300 Vorlagen geprüft. Aussagen zu Anbieter-
Latenz und Antwortqualität erfordern Messungen mit dem jeweiligen Modell.
