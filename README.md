# PhoneTube

Программа для просмотра YouTube на телефоне с Android: Shorts, комментарии, фоновое воспроизведение, картинка
в картинке, пропуск рекламы в роликах (SponsorBlock) и русская озвучка Яндекса.

Версия для компьютера: [YouDesk](https://github.com/Mourat/youdesk-releases).

## Установка

Скачайте файл `PhoneTube-*.apk` со страницы [выпусков](../../releases) и откройте его на телефоне. Android один раз попросит разрешить установку
из этого источника. Нужен Android 8 или новее.

## Сборка из исходного кода

Нужны Node.js, pnpm и Android SDK. Страницы у PhoneTube и YouDesk общие, приложение для Android лежит в папке `android/`.

```bash
pnpm install
pnpm run pack:android
cd android
./gradlew :app:assembleDebug
```

## Лицензия

AGPL-3.0. Сделано на основе [FreeTube](https://github.com/FreeTubeApp/FreeTube).
