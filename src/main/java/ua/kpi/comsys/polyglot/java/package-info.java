/**
 * Низькорівневий Java-шар: незмінні моделі (records) та репозиторій логів.
 *
 * <p>Контракт null-safety (JSpecify): увесь пакет {@link org.jspecify.annotations.NullMarked}, тобто
 * параметри та значення, що повертаються, за замовчуванням не можуть бути {@code null}. Винятки
 * позначені явно через {@link org.jspecify.annotations.Nullable}. Kotlin бачить такі типи як
 * {@code String?} і не дозволить використати їх без обробки.
 *
 * <p>Розмітка продубльована на рівні кожного типу: коли Kotlin читає Java з вихідних кодів того самого
 * модуля, package-level {@code @NullMarked} дає лише попередження, а class-level дає помилку компіляції.
 */
@NullMarked
package ua.kpi.comsys.polyglot.java;

import org.jspecify.annotations.NullMarked;
