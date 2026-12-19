# FirePlay na Windows i Fire TV

Otwórz PowerShell w katalogu pobranego projektu. Jeśli używasz istniejącej kopii
z poprawkami, najpierw zachowaj lokalne zmiany. Nie nakładaj ponownie starych łatek.
Zachowaj klucz podpisu APK i lokalne biblioteki OpenSSL. Wymagania opisano w głównym README.

```powershell
$env:FIREPLAY_TV = Read-Host "IPv4 Fire TV"
.\fireplay.ps1 doctor
.\fireplay.ps1 test
.\fireplay.ps1 install
.\fireplay.ps1 sender
.\fireplay.ps1 stream -Volume 70
```

Wpisz adres bez portu. Skrypt używa ADB na porcie 5555 i wysyła PCM na UDP 5055.
Jeżeli PowerShell blokuje lokalne skrypty, pojedyncze polecenie możesz uruchomić
przez `powershell -NoProfile -ExecutionPolicy Bypass -File .\fireplay.ps1 doctor`.

| Komenda | Działanie |
| --- | --- |
| help | Wyświetla składnię i opcje |
| doctor | Pokazuje wykryte ścieżki, SDK, NDK i obecność libcrypto.a |
| build | Buduje APK bez instalowania. Domyślne ABI to armeabi-v7a |
| install | Buduje, aktualizuje APK przez ADB i otwiera FirePlay |
| launch | Otwiera zainstalowaną aplikację |
| logs | Wyświetla filtrowany logcat |
| test | Uruchamia testy protokołu i benchmarku w Javie |
| sender | Testuje i kompiluje nadajnik Rust |
| stream | Wysyła dźwięk domyślnego wyjścia Windows |
| tone | Wysyła krótki sygnał co sekundę |
| fallback | Buduje i uruchamia nadajnik C# |

Opcje: `-TV` podaje IPv4 zamiast FIREPLAY_TV, `-Volume 0..100` reguluje strumień Rust
i sygnał testowy, `-Abi arm64-v8a` wymaga osobnej biblioteki ARM64.
Rust wymaga MSVC z narzędziami C++ i Windows SDK. Ctrl+C zatrzymuje nadajnik.
Dźwięk lokalny może nadal grać. Używaj zaufanej sieci domowej, ponieważ transmisja
obejmuje cały miks systemowy i nie jest szyfrowana ani uwierzytelniana.

## Kalibracja

Odłącz AirPlay. Włącz muzykę bez przerw na PC i uruchom stream. Na Fire TV wybierz
PC Audio → Auto benchmark przy zatrzymanym odbiorniku. W ciągu około 2–3 minut
aplikacja sprawdzi 10 par ustawień i zapisze najlepszą po ponownym teście.
Krótkie przerwy przy przełączaniu są oczekiwane. Stop anuluje pomiar.
Jeśli nie ma stabilnego wyniku, wróć ręcznie do 20/20 ms lub 40/40 ms.
Wartość kolejki nie obejmuje opóźnienia zestawu Echo. Local delay test generuje
błysk i dźwięk na Fire TV bez transmisji sieciowej. Porównaj je na nagraniu z telefonu.
