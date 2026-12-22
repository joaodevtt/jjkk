# AURA Escritor IA & Estúdio de Capas — Projeto Android (.APK)

Projeto Android nativo completo (**Kotlin + WebView + Criptografia Android Keystore + Exportação PDF nativa offline**), pronto para gerar o arquivo `.apk`.

## Como gerar o APK (2 opções)

### Opção 1 — Sem instalar nada (pelo GitHub Actions, até pelo celular)
1. Crie um repositório no **GitHub**.
2. Envie (upload) **todos os arquivos e pastas** desta pasta `AuraEscritorIA-Android` (incluindo a pasta oculta `.github/workflows/build-apk.yml`).
3. No GitHub, abra a aba **Actions**.
4. Clique em **Gerar APK Android** → **Run workflow**.
5. Quando terminar (~3 minutos), abra a execução concluída e baixe o artefato **`AuraEscritorIA-APK`** (dentro dele está o arquivo `app-debug.apk`).
6. No celular Android, abra o `app-debug.apk` e permita a instalação para testar.

### Opção 2 — No computador com Android Studio
1. Extraia este arquivo `.zip` em uma pasta no computador.
2. Abra o **Android Studio** → **Open** e selecione a pasta `AuraEscritorIA-Android`.
3. Aguarde a sincronização automática do Gradle (precisa de internet na primeira vez).
4. No menu superior, clique em **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
5. Ao concluir, clique em **locate** na notificação para pegar o `app-debug.apk` em `app/build/outputs/apk/debug/`.

## O que foi integrado nativamente no Android
- **Chave da NVIDIA segura:** salva localmente criptografada com **AES-256-GCM no Android Keystore** (`SecureStorage.kt`).
- **Chamadas à API sem erro de CORS:** requisições HTTP nativas (`NvidiaApiClient.kt`) com cancelamento real (`disconnect()`), verificação de internet e mensagens claras em português (401, 404, 429, 5xx, timeout).
- **PDF completo 100% offline:** gerador nativo A5 (`PdfExporter.kt` usando `android.graphics.pdf.PdfDocument`) colocando a capa desenhada na página 1 + folha de rosto + sinopse + personagens + capítulos paginados.
- **Salvar direto em Downloads:** `MediaStore.Downloads` no Android 10+ (pasta `Downloads/AuraEscritor/`) e seletor nativo SAF no Android 7–9.
- **Seletor de galeria/arquivos:** para escolher foto de fundo da capa e importar livros `.txt` / `.md`.

## Requisitos configurados
- `compileSdk` / `targetSdk`: 34 (Android 14)
- `minSdk`: 24 (Android 7.0 ou superior)
- Java 17 / Gradle 8.7 / AGP 8.5.2 / Kotlin 1.9.24
