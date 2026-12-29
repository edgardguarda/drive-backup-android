<img src="design/logotipo.png" alt="GGdrive" width="320">

App Android que guarda os arquivos do celular no seu próprio Google Drive e traz de volta quando você precisa. Feito em Kotlin com Jetpack Compose.

O GGdrive é um projeto independente e não é um produto do Google.

## O que o app faz
- **Backup:** Câmera, WhatsApp, Documentos, Downloads, qualquer pasta, cartão SD ou o celular inteiro. Dá para escolher os tipos de arquivo.
- **Restauração:** traz arquivos ou pastas do Drive para `Download/GGdrive`, conferindo o conteúdo e sem substituir nada.
- **Mesma estrutura no Drive:** `GGdrive/<aparelho>/Armazenamento interno/DCIM/Camera/...`. Quem usava a versão antiga continua na pasta `DriveBackup`.
- **Só envia o que mudou:** arquivo igual é reconhecido pelo MD5, inclusive após reinstalar o app. Nada é apagado no Drive.
- **Automático:** a cada hora, logo após fotos ou vídeos novos e ao abrir o app. Pode exigir Wi-Fi e carregador.
- **Rápido:** 10 arquivos pequenos e 4 grandes ao mesmo tempo, com retomada e ritmo ajustado ao limite do Drive.
- **Espaço:** mostra o que há livre, avisa quando não cabe tudo e deixa 1 GB para o Gmail.

Pastas ocultas, `Android/data` e `Android/obb` ficam de fora.

## Segurança
- Acesso `drive.file`: o app só vê os arquivos que ele mesmo criou.
- Só conexões criptografadas, com os certificados do sistema. O envio só aceita endereços do Google.
- O token do Google fica só na memória. Desconectar retira o acesso na Conta Google.
- Os dados do app não entram no backup do Android nem na troca de aparelho.
- Bloqueio opcional com a senha ou digital do celular, que também esconde o app em capturas e nos recentes.
- Nomes vindos do Drive são limpos antes de gravar, para nada sair da pasta de destino.

## Onde está cada parte
Em `app/src/main/java/com/seuapp/backup`:

| Pasta | O que tem |
|---|---|
| `ui/` | Telas em Compose, tema e logotipo |
| `worker/` | Backup e restauração em segundo plano, agendamento |
| `domain/` | Varredura, ordem de envio, tipos, caminhos e restauração |
| `data/remote/` | API do Google Drive, login, ritmo de envio |
| `data/local/` | Banco Room e preferências |

`design/` tem o logotipo em SVG e PNG. `app/src/test/` tem os testes contra um Google Drive simulado.

## Gerar o APK
Precisa de Java 17, Gradle 8.10 ou mais novo e Android SDK 35.

    gradle testDebugUnitTest assembleRelease

O APK sai em `app/build/outputs/apk/release/`. A cada envio para a `main`, o GitHub Actions também gera um, no artefato `GGdrive-apk`.

### Assinatura
O login do Google confere a assinatura do app. Crie o secret `DEBUG_KEYSTORE_BASE64` (Settings > Secrets and variables > Actions) com o `debug.keystore` em base64. Sem ele, cada build sai com outra SHA-1 e o login falha. Nunca envie a chave para o repositório.

## Login do Google
1. No [Google Cloud Console](https://console.cloud.google.com/), crie um projeto e ative a Google Drive API.
2. Configure a tela de permissão OAuth.
3. Crie um cliente OAuth do tipo Android com o pacote `com.seuapp.backup` e a SHA-1 da sua chave (`gradle signingReport`).

## Antes da Play Store
Ainda falta: chave de assinatura própria, `targetSdk 35`, justificativa para "Acesso a todos os arquivos" e para o serviço `dataSync`, e o formulário de segurança dos dados.

## Licenças e privacidade
A fonte Lexend usa a [SIL Open Font License](licenses/Lexend-OFL.txt). Veja a [Política de Privacidade](PRIVACY.md).
