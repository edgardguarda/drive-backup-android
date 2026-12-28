# DriveBackup — App Android Completo (Google Drive + Play Store Ready)

Projeto Android completo em **Kotlin + Jetpack Compose**, pronto para compilar e gerar o **APK** (no Android Studio ou automaticamente via GitHub Actions) e preparado para as regras da **Google Play Store**.

## O que o app faz
- **Escolha de pastas dentro do app:** Câmera, Downloads, WhatsApp, o celular inteiro ou qualquer pasta, inclusive no cartão SD.
- **Mesma estrutura no Drive:** `DriveBackup/<aparelho>/Armazenamento interno/DCIM/Camera/...`, uma pasta por aparelho.
- **Só envia o que mudou:** arquivo igual é ignorado (MD5) e arquivo alterado atualiza o que já está no Drive, inclusive após reinstalar o app.
- **Nada é apagado no Drive:** remover um arquivo do celular não remove o backup.
- **Envio rápido:** duas filas ao mesmo tempo, 10 arquivos pequenos e 4 grandes. Fotos, vídeos e documentos recentes vão primeiro. O ritmo se ajusta ao limite do Drive.
- **Espaço:** avisa quando não cabe tudo e deixa 1 GB livre, porque o espaço é dividido com o Gmail.
- **Automático:** verifica a cada hora, logo após fotos ou vídeos novos e ao abrir o app.

O app usa a permissão "Acesso a todos os arquivos". Sem ela, dá para usar o seletor do Android, com mais limites. Pastas ocultas, `Android/data` e `Android/obb` ficam de fora.

## Onde está cada parte
- `data/remote/DriveClient.kt`: API do Drive e upload resumível. `DriveFolders.kt`: estrutura de pastas.
- `domain/FileScanner.kt`: varredura das pastas. `FileBackup.kt`: decide entre ignorar, atualizar e criar.
- `worker/`: execução em segundo plano e agendamento. `ui/`: tela em Compose.
- `app/src/test/`: testes contra um Google Drive simulado (`gradle testDebugUnitTest`).

- **Compilação em nuvem (`.github/workflows/build-apk.yml`):** gera `app-release.apk` automaticamente ao enviar o código para um repositório no GitHub.

## Como gerar o APK agora

### Opção 1 — Android Studio (mais rápido se você já tem instalado)
1. Extraia o ZIP e abra a pasta no **Android Studio** (Ladybug ou mais recente).
2. Aguarde o sync do Gradle.
3. Conecte seu celular Android (com Depuração USB ativa) e clique em **Run**, ou vá em **Build > Build Bundle(s) / APK(s) > Build APK(s)**.

### Opção 2 — Sem Android Studio (GitHub Actions)
1. Crie um repositório no GitHub e suba o conteúdo desta pasta.
2. Abra a aba **Actions** → o workflow **Build Android APK** vai rodar automaticamente.
3. No final da execução, baixe o artefato **`DriveBackup-apk`** e instale no celular.

### Assinatura fixa no GitHub Actions
Crie o secret `DEBUG_KEYSTORE_BASE64` (**Settings → Secrets and variables → Actions**) com o `debug.keystore` em base64. Sem ele, cada build sai com uma SHA-1 diferente e o login do Google deixa de funcionar. Nunca envie o keystore para o repositório.

## Passo obrigatório para o login do Google Drive funcionar
Mesmo com o APK instalado, o Google só libera o token OAuth se você registrar a assinatura do app:
1. No [Google Cloud Console](https://console.cloud.google.com/), crie um projeto e ative a **Google Drive API**.
2. Em **Tela de permissão OAuth**, adicione o escopo `https://www.googleapis.com/auth/drive.file` e coloque seu e-mail em **Usuários de teste**.
3. Crie uma credencial **ID do cliente OAuth → Android**:
   - **Nome do pacote:** `com.seuapp.backup`
   - **Impressão digital SHA-1:** rode `./gradlew signingReport` (ou pegue a SHA-1 da chave debug/upload do Play Console).
4. Para publicar na Play Store, adicione também a SHA-1 de **Play App Signing**, a URL pública da **Política de Privacidade**, o formulário **Segurança dos dados** e a justificativa do Foreground Service **`dataSync`**.

## Privacidade
Veja a [Política de Privacidade](PRIVACY.md).
