# Použité části třetích stran

## Tabler Icons

Ikony v `AppIcons.kt`, <https://github.com/tabler/tabler-icons>.

```
MIT License

Copyright (c) 2020-2026 Paweł Kuna

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Lokální zpracování

- [LiteRT-LM pro Android](https://github.com/google-ai-edge/LiteRT-LM) 0.21.0 a LiteRT, [Apache 2.0](https://www.apache.org/licenses/LICENSE-2.0).
- Volitelné modely [Qwen3 0.6B](https://huggingface.co/litert-community/Qwen3-0.6B) a [Qwen3 1.7B](https://huggingface.co/litert-community/Qwen3-1.7B), Apache 2.0.
- Volitelné modely [Gemma 4 E2B](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm) a [Gemma 4 E4B](https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm), Apache 2.0.
- Volitelný [model Whisper](https://huggingface.co/ggerganov/whisper.cpp), [MIT](https://github.com/openai/whisper/blob/main/LICENSE).
- [whisper.cpp v1.8.3 včetně ggml](https://github.com/ggml-org/whisper.cpp/tree/v1.8.3)

```
MIT License

Copyright (c) 2023-2024 The ggml authors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

```
## onnx-asr

Převod zvuku na příznaky modelu (`app/src/main/assets/asr/nemo128.onnx` a `whisper128.onnx`) z verze 0.13.0,
<https://github.com/istupakov/onnx-asr>.

```
MIT License

Copyright (c) 2025 Ilya Stupakov

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## ONNX Runtime

Knihovna `com.microsoft.onnxruntime:onnxruntime-android`, <https://github.com/microsoft/onnxruntime>.

```
MIT License

Copyright (c) Microsoft Corporation

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Modely přepisu stahované samostatně

- [Parakeet Ultra](https://huggingface.co/Olicorne/parakeet-tdt-0.6b-v3-ultra-onnx), Olicorne, podle NVIDIA Parakeet TDT 0.6B v3, ONNX INT8, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).
- [CzechSpeech](https://huggingface.co/moravianai/CzechSpeech), Moravian AI, Whisper large-v3-turbo Q4_0, [CC BY-NC 4.0](https://creativecommons.org/licenses/by-nc/4.0/). Pro komerční využití je potřeba samostatná licence od Moravian AI. [Informace autorů](https://huggingface.co/moravianai/CzechSpeech/blob/main/NOTICE.md).

Modely se stahují beze změn přímo od autorů.
