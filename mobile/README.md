# Previo — app nativo Android

Este app nativo é o mesmo PWA (pasta `public/`) embrulhado com o
[Capacitor](https://capacitorjs.com/), mais uma função extra que o PWA sozinho
não consegue ter: ler as notificações do Mercado Pago assim que um pagamento
acontece e já lançar um gasto/recebimento "A revisar" direto no Previo, sem
precisar abrir o app.

## Como pegar o APK

O APK é compilado automaticamente pelo GitHub Actions (workflow
`Android build (Previo)`, arquivo `.github/workflows/android-build.yml`) —
não precisa de nada instalado no celular ou computador além do próprio GitHub.

1. Acesse a aba **Actions** do repositório no GitHub.
2. Abra a execução mais recente de **Android build (Previo)** (roda sozinha a
   cada push nas pastas `mobile/` ou `public/`, ou pode ser disparada na mão em
   "Run workflow").
3. Quando terminar (ícone verde), abra essa execução e baixe o artefato
   **previo-debug-apk** — é um `.zip` contendo o `app-debug.apk`.
4. Transfira o `.apk` pro celular (Google Drive, e-mail, cabo, etc.) e abra o
   arquivo nele.
5. O Android vai avisar que é de "fonte desconhecida" — é esperado, porque não
   é baixado da Play Store. Toque em **Instalar assim mesmo** (pode pedir pra
   permitir instalação desse app específico, é só confirmar).

## Depois de instalar

1. Abra o app e faça login normalmente (mesma conta do Previo na web).
2. Entre em **Configurações** → **Lançamento Automático (Android)**.
3. Toque em **Abrir ajuste** — isso abre a tela do Android de "Acesso a
   notificações". Encontre **Previo** na lista e ative.
4. Volte pro app: o status deve mudar pra "Ativado".

A partir daí, toda vez que o Mercado Pago mostrar uma notificação de
pagamento/recebimento, o Previo lança automaticamente uma transação com
categoria "A revisar" e mostra uma notificação própria com o botão
**Ajustar nome** — toca nela, digita o nome/categoria real, e a transação já
atualiza sozinha. Se não mexer em nada, o lançamento continua lá como
"A revisar", editável a qualquer hora dentro do app normalmente.

## Descoberta importante: o Mercado Pago só notifica quando você RECEBE

Confirmado num aparelho real: o app do Mercado Pago manda notificação do
sistema quando você **recebe** um Pix ("Seu dinheiro já está disponível"),
mas **não** manda nenhuma quando você **envia** um pagamento — nesse caso só
chega um e-mail de confirmação.

Por isso o `MpNotificationListenerService.kt` agora também escuta as
notificações do **Gmail** (`com.google.android.gm`), só pra pegar e-mails do
Mercado Pago com sinais claros de pagamento enviado ("foi enviado", "pago",
"debitado", etc.) — e ignora de propósito qualquer e-mail que pareça ser
sobre um recebimento, já que esse caso a notificação do próprio app já
cobre (evita lançar a mesma movimentação duas vezes).

Isso depende de duas coisas pro lado do e-mail funcionar:
- As notificações do Gmail precisarem estar ativadas e configuradas pra
  mostrar prévia do conteúdo (não só "X novas mensagens").
- O formato do e-mail ter sido reconhecido só com um exemplo real (um Pix
  pessoa-a-pessoa enviado). Outros tipos de pagamento (compra com QR code,
  boleto, cartão) podem vir em um e-mail com texto diferente, ou nem gerar
  e-mail — se algum desses não for capturado automaticamente, me manda o
  texto completo da notificação do Gmail nesse caso (expande ela) que eu
  ajusto o reconhecimento em `OUTGOING_WORDS` / `extractRecipientName()`.

## Ícone do app

O ícone que aparece na tela inicial do Android é gerado automaticamente no
build a partir do ícone oficial do Previo (`public/icon.svg`). Os arquivos-
fonte ficam em `mobile/resources/`:

- `icon.png` — ícone completo (fundo + símbolo), usado como fallback em
  versões antigas do Android.
- `icon-foreground.png` / `icon-background.png` — camadas separadas usadas
  pelo "ícone adaptativo" do Android (permite o sistema aplicar formatos
  diferentes — círculo, quadrado arredondado, etc. — sem cortar o símbolo).

O workflow roda `npx @capacitor/assets generate --android` logo depois de
`cap add android`, que lê esses três arquivos e gera todos os tamanhos/
densidades de ícone que o Android precisa. Pra trocar o ícone no futuro,
basta substituir os arquivos em `mobile/resources/` (mantendo os nomes e o
tamanho mínimo de 1024x1024) e rodar o build de novo — não precisa mexer no
workflow.

## Nome do pacote do Mercado Pago (confirmado)

`MpNotificationListenerService.kt` escuta notificações vindas dos pacotes
Android listados em `MP_PACKAGE_CANDIDATES`:

```kotlin
val MP_PACKAGE_CANDIDATES = setOf(
    "com.mercadopago.wallet",
    "com.mercadolibre.android.wallet"
)
```

O primeiro (`com.mercadopago.wallet`) já foi confirmado num celular real,
batendo com o link da própria página do app na Play Store
(`play.google.com/store/apps/details?id=com.mercadopago.wallet`).
- **Com ADB** (`adb shell dumpsys notification` enquanto uma notificação do
  Mercado Pago estiver na tela, procurando a linha `pkg=`).

Depois de confirmar, é só atualizar a lista acima (em
`mobile/native-overlay/java/app/previo/financas/MpNotificationListenerService.kt`)
e abrir um novo build.

## Por que o reconhecimento do valor pode falhar às vezes

O parser (`AMOUNT_PATTERN` / `looksLikeIncome` no mesmo arquivo) procura um
valor em "R$ 123,45" e as palavras "recebeu"/"recebido" no texto da
notificação, porque é assim que notificações de pagamento normalmente
aparecem. Se o Mercado Pago mudar o texto das notificações, ou mandar algo em
um formato diferente, pode ser necessário ajustar esse parser — nesse caso,
registre um exemplo do texto da notificação que falhou pra ajustar o padrão.
