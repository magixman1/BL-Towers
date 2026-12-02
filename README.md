# Light Towers BLE v4 — SmartThings Webhook Edition (Android APK)

Natywna aplikacja Android (Kotlin + Jetpack Compose) do sterowania świetlnymi barami Bluetooth LE (**ELK-BLEDOM / Elkotrol**) z wbudowanym lokalnym serwerem **Webhook HTTP dla SmartThings / Home Assistant**.

## Integracja ze SmartThings

1. Otwórz zakładkę **Webhook** w aplikacji i włącz **SmartThings Webhook Server** (domyślny port: `8765`).
2. Skopiuj wyświetlony adres IP urządzenia (np. `http://192.168.1.50:8765`).
3. W SmartThings użyj lokalnego sterownika Edge **Web Requestor** (TAustin) lub mostka **Home Assistant (`rest_command`)**, aby wywoływać adresy:
   - `GET http://<IP>:8765/power?state=on`
   - `GET http://<IP>:8765/power?state=off`
   - `GET http://<IP>:8765/color?hex=FF0000&brightness=150`
   - `POST http://<IP>:8765/webhook` z treścią `{"power":"on","hex":"00FF88","brightness":120}`
