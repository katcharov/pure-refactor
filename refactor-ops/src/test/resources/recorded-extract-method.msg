PureRefactor: Extract Mailer delivery helpers from send

Refactor-Ops-Version: 1
Refactor-Engine: intellij@0.6.1
Refactor-Engine-Config: model=static;lang=JDK_17;editorconfig-plugin=on;nullable=ide-default;notnull=ide-default;extract-annotations=off;method-parameters-wrap=code-style;lparen-newline=code-style;classpath=e3b0c44298fc1c14

```refactor-ops
[
  {
    "op": "extract_method",
    "file": "core/src/main/java/org/example/mail/Mailer.java",
    "anchor": "Mailer#send(Recipient,Message)",
    "range": [
      30,
      9,
      51,
      9
    ],
    "name": "deliver"
  },
  {
    "op": "extract_method",
    "file": "core/src/main/java/org/example/mail/Mailer.java",
    "anchor": "Mailer#deliver(Recipient,Message)",
    "range": [
      55,
      9,
      66,
      9
    ],
    "name": "openConnection"
  },
  {
    "op": "extract_method",
    "file": "core/src/main/java/org/example/mail/Mailer.java",
    "anchor": "Mailer#openConnection(Recipient)",
    "range": [
      60,
      28,
      60,
      71
    ],
    "name": "resolveHost"
  }
]
```
