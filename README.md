# Converte HQ para Kindle

Aplicativo Android nativo para preparar histórias em quadrinhos para leitura no Kindle.

## Estado atual

Primeira versão técnica: interface Android em Jetpack Compose e conversão de arquivos **CBZ para EPUB 3 Fixed Layout**.

- Importação pelo seletor de arquivos do Android.
- Ordenação natural dos nomes das páginas.
- Preservação dos arquivos de imagem originais.
- Geração de EPUB com uma página por documento XHTML.
- Exportação pelo seletor de destino do Android.
- Compilação de APK de depuração pelo GitHub Actions.

## Limitações desta versão

CBR, PDF e EPUB como entrada, divisão automática por tamanho, histórico persistente, capa/metadata avançada e validação em dispositivos Kindle ainda não estão implementados. A saída precisa ser testada com EPUBCheck e no Kindle Colorsoft antes de ser considerada validada.

## Compilar

O workflow em `.github/workflows/android-build.yml` gera o APK de depuração em cada push para `main` e também pode ser executado manualmente. O arquivo fica nos artefatos da execução do GitHub Actions.
