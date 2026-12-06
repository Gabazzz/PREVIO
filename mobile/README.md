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

## Ponto em aberto: nome do pacote do Mercado Pago

`MpNotificationListenerService.kt` escuta apenas notificações vindas dos
pacotes Android listados em `MP_PACKAGE_CANDIDATES`:

```kotlin
val MP_PACKAGE_CANDIDATES = setOf(
    "com.mercadopago.wallet",
    "com.mercadolibre.android.wallet"
)
```

Isso é uma suposição — ainda não foi confirmado num celular real. Se depois de
ativar o acesso a notificações nada for lançado automaticamente ao fazer um
Pix, o nome real do pacote precisa ser conferido:

- **Sem ADB**: Configurações do Android → Apps → Mercado Pago → ícone de
  informação/"sobre" costuma mostrar o nome do pacote; ou qualquer app de
  "informações de apps instalados" da Play Store.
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
