# Instalar no seu BYD com um agente de IA

Este guia foi escrito para você entregar a um agente de código (Claude Code, Codex, Cursor, Gemini CLI etc.) e ele fazer a instalação por você. Funciona em qualquer computador na mesma rede Wi-Fi do carro.

## O que você precisa ter

- Um BYD com central DiLink e Android 10 ou mais novo. Este fork foi testado num Dolphin Mini GS (DiLink 3.0, Android 10).
- **Depuração ADB ligada na central** (nas opções de desenvolvedor do carro) e o carro na mesma rede do computador, por exemplo o hotspot do celular.
- Uma **chave da API do Gemini**, que é grátis no [Google AI Studio](https://aistudio.google.com/). O app não vem com chave nenhuma.
- Internet na central (hotspot do celular serve).

## Texto para colar no seu agente

> Clone https://github.com/sniperpsp/BYD-Assistant-NG (branch `pt-br`) e siga o arquivo `INSTALAR-COM-AGENTE.md` para instalar o app na central do meu BYD. O IP do carro na rede é `<IP_DO_CARRO>`. Não peça nem grave minha chave do Gemini: eu digito ela no próprio carro.

## Passos (para o agente)

### 1. Conseguir o APK

**Opção A, mais rápida:** baixe o APK base da página de [Releases](https://github.com/sniperpsp/BYD-Assistant-NG/releases). É a versão de teste (debug) que roda no carro do autor. O pacote se chama `com.bydassistantng.dev`.

**Opção B, compilar:** precisa de JDK 21 e do Android SDK.

```bash
git clone -b pt-br https://github.com/sniperpsp/BYD-Assistant-NG.git
cd BYD-Assistant-NG
./gradlew testDebugUnitTest assembleDebug
# APK em app/build/outputs/apk/debug/
```

### 2. Conectar no carro

```bash
adb connect <IP_DO_CARRO>:5555
adb devices          # deve listar <IP_DO_CARRO>:5555  device
```

Se a central perguntar "Permitir depuração USB?", aceite e marque para lembrar.

### 3. Instalar só para o usuário principal

```bash
adb install -r --user 0 <arquivo>.apk
```

Use sempre `--user 0`. Sem ele, o Android instala uma cópia também no segundo usuário do carro (a tela do passageiro), e o carro passa a pedir autorização de ADB a cada partida. Se isso já aconteceu: `adb shell pm uninstall --user 999 com.bydassistantng.dev`.

### 4. Abrir e configurar (feito pela pessoa, na tela do carro)

```bash
adb shell monkey -p com.bydassistantng.dev -c android.intent.category.LAUNCHER 1
```

Na tela do carro, a pessoa:
1. Permite o microfone.
2. Digita a chave do Gemini.
3. Escolhe o nome que o assistente atende (padrão: Claudinho).
4. Liga o botão do volante / serviço de acessibilidade quando o app pedir. O app se dá as permissões sozinho pelo ADB local, por isso a central pode perguntar de novo "Permitir depuração USB?". Aceite.

Depois, nas Configurações do app, vá em Carro → *Abrir configurações de inicialização automática*. Na tela da central que abrir, **desligue** a chave deste app. Na BYD, a central só abre o app sozinha na partida quando essa chave está desligada.

### 5. Conferir se está ouvindo

```bash
adb shell settings get secure enabled_accessibility_services   # deve conter com.bydassistantng.dev/com.bydassistantng.service.WheelKeyService
adb shell dumpsys accessibility | grep -E "Bound services|Binding services"
adb shell run-as com.bydassistantng.dev tail -20 files/app_log.txt
```

Está certo quando o log mostra `Connected, watching key 320` e `Listening for the name`. Diga o nome em voz alta: o app toca um bipe e espera o pedido.

## Se der problema

- **O serviço aparece em "Binding services" e não ouve o nome.** O Android travou ao ligar o serviço. A partir desta versão o app se reinicia sozinho para destravar. Para destravar na mão: `adb shell am force-stop com.bydassistantng.dev` e abra o app de novo (passo 4).
- **Depois de atualizar o APK, o serviço não volta.** Tire o serviço da lista e coloque de novo:
  ```bash
  SV=com.bydassistantng.dev/com.bydassistantng.service.WheelKeyService
  S=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')
  BASE=$(echo "$S" | sed "s#:$SV##; s#$SV:##")
  adb shell settings put secure enabled_accessibility_services "$BASE"; sleep 3
  adb shell settings put secure enabled_accessibility_services "$BASE:$SV"
  adb shell settings put secure accessibility_enabled 1
  ```
- **Não use `uiautomator dump` com o app rodando.** Ele desliga todos os serviços de acessibilidade, inclusive o que escuta o nome, e corta a conversa.
- **"Cota excedida" (erro 1011):** a chave do Gemini estourou o limite grátis. O app tenta de novo sem a pesquisa na web, mas pode ser preciso esperar ou usar outra chave.

## O que não funciona

Vidros, faróis, bancos e regeneração: o carro bloqueia esses comandos para apps de terceiros.
