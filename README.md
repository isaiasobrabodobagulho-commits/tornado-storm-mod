# Tornado Storm (Minecraft Forge 1.20.1)

Mod de tornados para **Minecraft Java Edition 1.20.1 (Forge)** com todas as escalas **EF0 a EF5**, funil 3D volumétrico multi-camadas, nuvem-parede, detritos voadores e física de sucção em espiral — **otimizado para rodar liso no celular (MJ Launcher / MojoLauncher / PojavLauncher com Helio G99)** e no PC.

## Escalas EF0 – EF5

| Escala | Classificação | Ventos | Destruição |
| :--- | :--- | :--- | :--- |
| **EF0** | Leve (Gale) | 105–137 km/h | Folhas, grama, flores, vinhas, neve fina |
| **EF1** | Moderado | 138–177 km/h | Vidro, gelo, lã, plantações, cercas leves |
| **EF2** | Significativo | 178–217 km/h | Tábuas, troncos, terra, areia, cascalho |
| **EF3** | Severo | 218–266 km/h | Pedregulho, tijolos, arenito, construções |
| **EF4** | Devastador | 267–322 km/h | Pedra lisa, tijolos de pedra, ardósia, raios |
| **EF5** | Catastrófico | > 322 km/h | Quase tudo (exceto Bedrock, Obsidian, Barreiras) + raios frequentes |

## Comandos (`/tornado`)

- `/tornado <EF0|EF1|EF2|EF3|EF4|EF5>` — Spawna um tornado da escala escolhida ~22 blocos à sua frente.
- `/tornado spawn <EF0..EF5> [x y z] [duracao_segundos] [parado:true|false]` — Controle total de posição, tempo de vida e se ele se move ou fica parado.
- `/tornado clear` — Dissipa suavemente todos os tornados ativos e limpa detritos.
- `/tornado list` — Lista os tornados ativos, coordenadas e tempo restante.
- `/tornado griefing <true|false>` — Liga/desliga a destruição de blocos.
- `/tornado perf <low|medium|high>` — Ajusta a qualidade/peso gráfico em tempo real (`medium` é o padrão ideal para Helio G99; use `low` se quiser FPS ainda maior).
- `/tornado info` — Mostra a tabela das escalas no chat.

## Como compilar no GitHub Actions

1. Crie um repositório no GitHub e envie todos os arquivos desta pasta (incluindo `.github/workflows/build.yml`).
2. Abra a aba **Actions** do seu repositório no GitHub.
3. Clique no workflow **Compilar Mod Tornado Storm (Forge 1.20.1)** e depois em **Run workflow** (ou aguarde rodar automaticamente após o push).
4. Quando ficar verde (✓), abra a execução e role até **Artifacts** no final da página.
5. Baixe o arquivo `tornadostorm-1.20.1-forge.zip`, extraia o `.jar` e coloque na pasta `.minecraft/mods` do seu MJ Launcher!
