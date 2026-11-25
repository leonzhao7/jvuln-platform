# Third-party notices

## pi-optchat

The memory core is a Java adaptation of pi-optchat 0.11.12 by Jonas Silva:

https://github.com/jonaslsaa/pi-optchat

Reference implementation: `src/core/memory.ts`, `src/core/messages.ts`,
`src/core/store.ts`, and `src/core/compactor.ts`. The original implementation is
licensed under MIT; its copyright and license are retained in
[LICENSE.pi-optchat](LICENSE.pi-optchat).

## Victor Taelin's OptChat recipe

The binary summary tree, zoomable history and bounded view design originate
from Victor Taelin's publicly shared OptChat recipe, also credited upstream:

https://gist.github.com/VictorTaelin/91837951a5ce5b38f341ec1ba1df6449

The recipe's prompt text is not relicensed by pi-optchat's MIT grant. This
module uses newly written prompts rather than copying that attributed text.

No Pi runtime or Node package is bundled with this Java module.
