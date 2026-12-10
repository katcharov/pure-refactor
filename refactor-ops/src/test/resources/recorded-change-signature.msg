PureRefactor: Reorder Mailer.sendAsync's parameters to match its sync twin

recipient, message, callback (callback last), the order of send, so the two
read as a pair.

Refactor-Ops-Version: 1
Refactor-Engine: intellij@0.6.1
Refactor-Engine-Config: model=static;lang=JDK_1_8;editorconfig-plugin=on;nullable=org.example.annotations.Nullable;notnull=org.example.annotations.NonNull;extract-annotations=off;method-parameters-wrap=chop-down-if-long;lparen-newline=on;classpath=9c1f0b55d3e2a7b4

```refactor-ops
[
  {
    "op": "change_signature",
    "file": "core/src/main/java/org/example/mail/Mailer.java",
    "anchor": "Mailer#sendAsync(Message,Recipient,Callback)",
    "range": [
      42,
      17,
      42,
      25
    ],
    "order": [
      "recipient",
      "message",
      "callback"
    ]
  }
]
```
