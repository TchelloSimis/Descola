# Descola

Recorte fotos, transforme vídeos em figurinhas com som e monte pacotes para WhatsApp e WhatsApp Business. Você pode criar e editar sem internet: o recorte automático roda no celular e os originais continuam editáveis.

**[Baixar o APK para Android](https://github.com/TchelloSimis/Descola/releases/latest)** · Android 12 ou superior · ARM64 e x86-64

## Filtros

Abra **Filtros** e toque nas miniaturas para combinar efeitos. Os números mostram a ordem de aplicação. Toque de novo na miniatura para ajustar a intensidade, mudar a ordem, comparar com a camada desligada ou excluir o efeito. **Combinações** tem receitas prontas e guarda a sua favorita, uma para fixas e outra para animadas.

- **Deep fry** estoura as cores e o contraste. **JPEG** comprime a imagem de verdade antes de gerar o WebP. Experimente trocar a ordem dos dois.
- **Datamosh**, só para animadas, compara blocos de dois instantes do clipe e desloca pedaços do quadro de referência. Funciona sobre os pixels, sem corromper o arquivo. O efeito aparece melhor quando há movimento.
- **Pixel sort**, **VHS**, **Derreter**, **Olho de peixe**, **1 bit**, **Xerox**, **RGB** e **Térmico** podem entrar na mesma sequência.
- Em uma animação, ative **Variar** para definir a intensidade no início e no fim. Uma mesma combinação pode, por exemplo, começar limpa e terminar irreconhecível. Os filtros atingem a composição inteira, inclusive texto e desenho.

As miniaturas usam um quadro de referência. A prévia maior acompanha as alterações. Compressão e redução de quadros para caber nos limites do WhatsApp podem mudar o resultado final.

## Primeira figurinha

Na barra inferior, o lápis abre **Criar**. Na versão 1.4.1, uma figurinha com a ponta dobrada identifica **Pacotes**. Toque nela para rever suas figurinhas.

1. Escolha **Fixa** ou **Animada**. Em **Foto ou vídeo**, abra uma foto, GIF, WebP ou vídeo. Também dá para usar a câmera ou começar com a tela em branco. Você pode compartilhar uma imagem ou vídeo de outro app para o Descola.
2. Abra **Recorte** para separar o objeto do fundo. Com dois dedos, aproxime ou mova a imagem. Em **Prévia**, escolha xadrez, branco ou preto e ajuste quanto da área removida quer ver. Essas opções não alteram a figurinha salva.
3. Adicione textos e filtros ou abra **Mais** para ajustar a imagem, as cores, a borda e o fundo, desenhar e editar os emojis e a descrição. Em **Animar**, mude o movimento, a duração e a cadência. Num vídeo, também dá para escolher o início, mudar a velocidade, inverter ou fazer ida e volta. Para uma figurinha fixa, use a barra para escolher um quadro.
4. Em **Som**, grave, escolha um arquivo ou use o áudio do vídeo. Arraste as extremidades da onda para aparar o trecho e ajuste o volume e as rampas de entrada e saída.
5. Salve num pacote. Com **3 a 30** figurinhas do mesmo tipo, toque em **Adicionar ao WhatsApp** e confirme no aplicativo de destino. A versão do WhatsApp para Android precisa ser **2.26.48.10 ou posterior** para sons. Em versões anteriores o pacote pode entrar sem eles. A reprodução é por toque. Compartilhar só o WebP não inclui o áudio.

## Recorte

Em fotos, ative **Automático** e abra **Refinar**. Escolha **Manter** ou **Remover** e toque na imagem. Use **Desfazer** para voltar um ponto. A correção usa as bordas e as cores perto do toque. Se precisar de um traço exato, use o pincel ou o laço. Os pontos refinam o resultado localmente; eles não são uma entrada do U²-Net.

Em um vídeo animado, escolha como o recorte automático deve se comportar:

- **Fixa** usa a mesma máscara durante todo o clipe. Funciona bem com a câmera parada e pouco movimento.
- **Por quadro** recalcula o recorte a cada instante. Tanto aqui quanto em **Fixa**, o pincel e o laço valem para o clipe inteiro.
- **Contínua** compara quadros próximos para reduzir a oscilação das bordas. Os traços manuais ficam guardados, sem efeito. Volte a outro modo para usá-los de novo.

Fotos e máscaras fixas usam o U²-Net completo. Os dois modos móveis usam a versão compacta, U²-NetP, ou a rede completa com **Mais detalhes**. A primeira passagem pode demorar. Cabelo, transparências, oclusões e cenas com vários objetos ainda podem confundir o recorte. O modelo destaca o que parece mais saliente, sem identificar uma pessoa específica.

## Prévia com som

Na figurinha animada, ative o som junto à reprodução no editor ou na prévia ampliada do pacote. O trecho começa com a animação e recomeça a cada volta. Se ele for mais curto, o restante da volta fica em silêncio. Para ouvir um trecho mais longo por inteiro, use o controle de audição em **Som**. A faixa é separada do vídeo original: inverter a imagem ou mudar sua velocidade não inverte nem acelera o som.

## Biblioteca, privacidade e recuperação

- Procure por nome, autor, texto, emoji ou descrição. Escolha capa, ordem e favoritos, edite de novo, duplique ou copie uma figurinha para outro pacote do mesmo tipo.
- O editor mantém um rascunho local, com gravação após uma pausa na edição. O histórico de desfazer/refazer fica em memória. O menu do pacote salva uma **cópia editável em ZIP** com os originais integrais, inclusive trechos cortados. Guarde-a em lugar seguro. **Restaurar cópia** cria outro pacote sem substituir o original. O ZIP abre no Descola, não no WhatsApp. Cópias da versão 1.0 continuam legíveis. Use a versão 1.1 ou posterior para restaurar filtros e a 1.2 ou posterior para animações acima de 24 quadros/s e recortes por quadro com Mais detalhes. Cópias com pontos de correção, máscara contínua ou uma máscara automática guardada mas desativada exigem a versão 1.4 ou posterior.
- O WhatsApp pode ler a versão proposta enquanto você confirma a adição (até dez pacotes por aplicativo). Se cancelar, a versão anterior volta a valer. O Descola fornece a capa, os dados do pacote, os WebP e os sons associados, não os originais. Para atualizar uma versão, adicione-a outra vez. Para revogar o acesso, use **Ajustes**; para remover a cópia do WhatsApp, use o próprio WhatsApp. O botão de adicionar não comprova aceite pelo destino.
- O app não pede acesso geral ao armazenamento. A gravação requer microfone. Os arquivos são privados do app, exceto quando exportados; desinstalar pode apagar a biblioteca. A cópia manual é importante antes de trocar de aparelho. Cada ZIP aceita até 512 MiB de dados descompactados.

## Atualizações

Em **Ajustes → Atualizações**, confira a versão instalada e procure uma atualização. Por padrão, o Descola consulta os dados da [última versão estável](https://github.com/TchelloSimis/Descola/releases/latest) ao iniciar e ao entrar em Ajustes. Você pode desligar a busca automática e continuar verificando manualmente. Se uma versão mais nova estiver disponível, um ponto na engrenagem indica a novidade.

A consulta é pública, sem conta nem chave de acesso. O aplicativo usa a permissão de internet para consultar o GitHub; não envia suas fotos, vídeos, áudios ou pacotes. A edição local não depende dessa consulta. Para atualizar, abra a página da versão e instale o APK sobre a versão anterior, sem desinstalar. O Descola não baixa nem instala atualizações por conta própria.

## Formatos e código

WebP 512 × 512 com margem transparente, até 100.000 bytes fixo ou 500.000 animado; capa PNG 96 × 96. Vídeos novos usam a cadência da fonte até 30 quadros/s. Ajuste em **Animar → Quadros/s**. O codificador adapta a compressão à cena, junta quadros idênticos e só então, se necessário, reduz a cadência. Um trecho menor deixa mais espaço para detalhes. Animações e sons têm até 10 s. O áudio é Ogg Opus mono a 48 kHz, servido separadamente. [Contrato oficial de figurinhas Android](https://github.com/WhatsApp/stickers/blob/main/Android/README.md).

`app/src/main/java/com/tchello/descola` contém o editor Compose, a biblioteca, a persistência, os codecs e a integração. A interface usa Material 3 Expressive. `AppGlyphs.kt` reúne os vetores dos controles e `FamilyGlyph.kt` desenha os ícones animados da barra inferior. A codificação animada usa libwebp 1.6.0 via JNI. Origem e licenças de U²-Net, U²-NetP e ONNX Runtime em `app/src/main/assets/models/`; avisos de libwebp em `app/src/main/assets/notices.txt`. A fotografia de café usada nos testes e na panorâmica de teste é de Rachel Michetti, CC0, distribuída pelo scikit-image.

## Compilar

JDK 17, Android SDK 36, NDK 27.1.12297006, CMake 3.22.1, `ANDROID_HOME` ou `local.properties` configurado. O wrapper fixa o Gradle; a primeira compilação baixa dependências. O CMake verifica o SHA-256 do arquivo oficial `libwebp-1.6.0.tar.gz`. Para usar uma cópia local, defina `LIBWEBP_ARCHIVE` com o caminho absoluto do arquivo antes de configurar a compilação. Este repositório não inclui senha nem chave de assinatura.

```sh
./gradlew --no-daemon --max-workers=2 :app:assembleDebug
./gradlew --no-daemon --max-workers=2 :app:assembleRelease :app:assembleReleaseAndroidTest :app:lintRelease
```

Para distribuir a release, confira alinhamento e assine o APK com `apksigner`. Atualizações devem usar a mesma chave. Para testar a versão de distribuição em emulador isolado, assine com a mesma chave os APKs de aplicação e instrumentação, instale-os e execute:

```sh
adb shell am instrument -w com.tchello.descola.test/androidx.test.runner.AndroidJUnitRunner
```

Os testes de instrumentação cobrem recorte, rascunho e restauração, intensidade e repetibilidade dos filtros, WebP animado e Opus, publicação e revogação via provedor, além da validação das versões e do controle de consultas. Capturas, ensaios de gesto e medições de bancada não são dependências do projeto.
