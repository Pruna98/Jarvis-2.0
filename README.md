# Джарвис 2.0

Личное Android-приложение. Репозиторий приватный.

## Текущий этап

- Базовая Android-оболочка на Kotlin.
- Экран чата-заглушки.
- GitHub Actions для сборки подписанного release APK.
- Подпись PKCS12 через GitHub Actions Secrets.

## Секреты репозитория

- `KEYSTORE_BASE64`
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

Закрытый ключ и пароли не хранить в Git.

## Сборка

Workflow запускается при push в `main` или вручную через Actions → Android APK → Run workflow.

Это пока каркас: локальная языковая модель, память, координатор и расширения ещё не интегрированы.
