# Game GC Bench

Proiectul demonstrativ pentru articolul **„Analiza impactului Garbage Collector-ului și a compilatorului JIT asupra stabilității cadrelor (frame time) în jocurile dezvoltate în Java”**.

Articolul: [`articol/MIP.pdf`](articol/MIP.pdf) (sursele LaTeX și figurile sunt în același folder).

Este o simulare de joc 2D de tip *bullet hell*: mii de inamici se deplasează și trag, jucătorul trage în spirală, iar gloanțele, particulele și evenimentele sunt create și distruse continuu. Programul măsoară durata fiecărui cadru și o salvează în CSV. Rulând aceeași simulare cu diferiți Garbage Collectori și moduri de compilare, se vede cum afectează fiecare **sacadările** jocului.

## Cerințe

| Ce | Versiune | Observații |
|---|---|---|
| JDK | **25** (LTS) | Trebuie să includă Shenandoah: Eclipse Temurin, Amazon Corretto sau JetBrains Runtime (cel din IntelliJ). Unele build-uri Oracle JDK nu au Shenandoah. |
| Python | 3.10+ | doar pentru analiză: `pip install pandas matplotlib numpy` |

Nu e nevoie de Maven sau Gradle: proiectul nu are dependențe externe.

Dacă `java` nu e în `PATH`, setează `JAVA_HOME`. De exemplu, cu JDK-ul inclus în IntelliJ IDEA:

```powershell
$env:JAVA_HOME = "C:\Program Files\JetBrains\IntelliJ IDEA 2026.2\jbr"
```

## Pornire rapidă

**1. Compilare**

```bash
javac -d out/classes src/gamebench/*.java
```

**2. Vezi jocul (fereastră Java2D)**

```bash
java -cp out/classes gamebench.Main --render --duration 30
```

**3. O singură măsurătoare (fără fereastră)**

```bash
java -Xms2g -Xmx2g -XX:+UseZGC -cp out/classes gamebench.Main --mode naive --duration 60 --out zgc.csv
```

La final, programul afișează metricile din articol: medie, p99, p99,9, max, 1% low FPS și cadrele peste buget.

## Rularea experimentelor din articol

Scriptul compilează proiectul și rulează toate combinațiile, de câte `Runs` ori, fiecare rulare într-un JVM nou. Ordinea e intercalată (rularea 1 pentru toate configurațiile, apoi rularea 2 etc.), ca variațiile mașinii să nu afecteze o singură configurație.

**Windows (PowerShell):**

```powershell
.\run_benchmarks.ps1                                            # Experimentele 1 și 3: 6 GC-uri × 2 moduri × 10 rulări × 120 s (~4 ore)
.\run_benchmarks.ps1 -Runs 2 -Duration 20                       # verificare rapidă (~10 min)
.\run_benchmarks.ps1 -Configs g1,g1-c1,g1-aot -Duration 40      # Experimentul 2: warm-up JIT
.\run_benchmarks.ps1 -Entities 2000,4000,6000,8000 -Modes naive # Experimentul 4: scalabilitate
.\run_benchmarks.ps1 -Jfr                                       # adaugă înregistrări Java Flight Recorder
```

**Linux / macOS:**

```bash
./run_benchmarks.sh
RUNS=2 DURATION=20 ./run_benchmarks.sh
CONFIGS="g1 g1-c1 g1-aot" DURATION=40 ./run_benchmarks.sh
```

Toate cele patru experimente, unul după altul (~6,5 ore):

```powershell
.\run_all.ps1 -Java "C:\cale\catre\jdk-25\bin\java.exe"
```

Rulările pot fi oprite oricând: la repornire, scriptul sare peste rulările deja terminate (cele care au fișierul `runN.csv`) și continuă de unde a rămas. Pentru a repeta o rulare, mută-i fișierele `runN.csv`, `gc_runN.log` și `stdout_runN.txt` din folderul rezultatelor și pornește scriptul din nou.

Pentru măsurători curate: închide celelalte aplicații, conectează laptopul la priză, folosește profilul de energie „Performanță maximă” și nu folosi calculatorul cât rulează. Rulările făcute în timp ce calculatorul era folosit au ieșit de până la 4 ori mai lente, pentru toți colectorii deodată.

**Analiza rezultatelor:**

```bash
python analyze.py            # --png scrie și copii PNG ale graficelor; --warmup S schimbă perioada exclusă (implicit 10 s)
```

Fișierele generate în `results/analysis/`:

| Fișier | Conținut | Unde intră în articol |
|---|---|---|
| `table_<exp>.tex` | rândurile tabelului de frame time | Tabelul „Timpul de cadru…” |
| `table_gc_<exp>.tex` | numărul, totalul și maximul pauzelor GC | tabel suplimentar |
| `timeline_<exp>.pdf` | timpul de cadru în timp, cu pauzele GC marcate | Figura „Evoluția timpului de cadru” |
| `tail_<exp>.pdf` | fracția cadrelor mai lente decât x (log-log) | Figura „Distribuția timpilor de cadru” |
| `warmup_<exp>.pdf` | primele 30 s, mediana pe rulări | Figura de warm-up |
| `pooling_e<N>.pdf` | alocare naivă vs. object pooling | Experimentul 3 |
| `scaling_<mod>.pdf` | p99 în funcție de numărul de inamici | Experimentul 4 |
| `summary.csv`, `runs.csv` | toate cifrele, cu interval de încredere 95% | — |

`<exp>` are forma `naive_e4000` (mod + număr de inamici).

## Configurațiile testate

| Nume | Opțiuni JVM |
|---|---|
| `parallel` | `-XX:+UseParallelGC` |
| `g1` | `-XX:+UseG1GC` |
| `g1-tuned` | `-XX:+UseG1GC -XX:MaxGCPauseMillis=5` |
| `zgc` | `-XX:+UseZGC` (generațional; singurul mod din Java 24 încoace) |
| `shenandoah` | `-XX:+UseShenandoahGC` |
| `shenandoah-gen` | `-XX:+UseShenandoahGC -XX:ShenandoahGCMode=generational` |
| `g1-c1` | G1 + `-XX:TieredStopAtLevel=1` (doar compilatorul C1) |
| `g1-aot` | G1 + cache AOT (Project Leyden), creat automat printr-o rulare de antrenament de 30 s |

Toate rulează cu `-Xms2g -Xmx2g -XX:+AlwaysPreTouch` și cu log-uri GC (`-Xlog:gc*`).

## Opțiunile simulării

```text
--mode naive|pooled   stilul de alocare (implicit naive)
--entities N          numărul de inamici (implicit 4000)
--duration S          secunde de rulare (implicit 60)
--fps N               limita de cadre, 0 = nelimitat (implicit 60)
--warmup S            secunde excluse din sumarul afișat (implicit 10)
--world-mb N          date de nivel de lungă durată, în MiB (implicit 512)
--stream-rate N       chunk-uri de nivel înlocuite pe secundă (implicit 60)
--seed N              sămânța generatorului aleator (implicit 42)
--render              deschide o fereastră și desenează jocul
--out FILE            fișierul CSV cu cadrele (implicit frames.csv)
```

## Cum funcționează

```text
src/gamebench/
  Main.java           bucla de joc: update → (render) → înregistrare → așteptare până la următorul cadru
  NaiveWorld.java     jocul scris „naiv”: vectori imutabili, obiecte noi pentru fiecare glonț/particulă/eveniment
  PooledWorld.java    același joc, „prietenos cu GC-ul”: obiecte prealocate și refolosite, zero alocări pe cadru
  ChunkStreamer.java  date de nivel de lungă durată (ca terenul unui joc open-world), parțial înlocuite continuu
  FrameRecorder.java  înregistrează cadrele în array-uri prealocate și calculează metricile
  GameWindow.java     fereastra Java2D opțională
  Params.java         constantele jocului, comune ambelor moduri
```

**Decizii de proiectare (importante pentru validitatea rezultatelor):**

- **Pas de timp fix** (1/60 s). Fiecare rulare simulează exact aceleași cadre, indiferent de GC sau de viteza mașinii.
- **Măsurarea nu alocă memorie.** Timpii se scriu în array-uri `long[]` prealocate, iar CSV-ul se scrie doar la final.
- **Așteptare activă între cadre.** Pe Windows, `Thread.sleep`/`parkNanos` au depășit ținta cu până la ~12 ms, ceea ce ar fi adăugat sacadări care nu vin de la GC. Bucla așteaptă activ (ca o sincronizare V-Sync) și ocupă astfel un nucleu.
- **Două metrici pe cadru.** `work_ms` e timpul de lucru (update + render), iar `interval_ms` e timpul dintre începuturile a două cadre consecutive, adică ce percepe jucătorul.
- **Timestamp-uri pe ceasul JVM** (`uptime_ms`), același ca în `-Xlog:gc*:…:uptime`, ca pauzele GC să poată fi puse în dreptul cadrelor afectate.
- **ChunkStreamer e la fel în ambele moduri**, pentru că modelează date care nu pot fi refolosite (nivelul jocului). Object pooling elimină doar gunoiul de scurtă durată.

## Fișierul CSV

```text
frame,uptime_ms,work_ms,interval_ms
0,52.1234,3.8120,
1,68.7901,3.1022,16.6667
```
