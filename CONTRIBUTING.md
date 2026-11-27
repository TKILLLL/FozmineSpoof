# 🤝 Contributing to FozmineSpoof

First off, thank you for considering contributing to **FozmineSpoof**! It's contributions like yours that make this project robust, fast, and feature-rich.

---

## 📜 Code of Conduct

* Be respectful, collaborative, and constructive in all discussions, issues, and code reviews.
* Focus on maintaining high performance, minimal memory footprint, and zero TPS overhead for production Minecraft servers.
* Respect project design patterns, particularly around thread-safety, NMS version isolation, and asynchronous I/O.

---

## 🛠️ How to Set Up Your Development Environment

### Prerequisites
* **JDK 17**: Default build JDK and target for `fozminespoof-core` and legacy bridges (`v1_19_4` to `v1_20_4`).
* **JDK 21**: Required for modern Paperweight bridges (`v1_20_6` to `v1_21_11`).
* **JDK 25**: Required for next-generation Paperweight bridges (`v26_1_1` and `v26_2`).
* **Git**

Gradle toolchains will automatically detect and use the appropriate JDKs if they are installed in standard locations (e.g., via SDKMAN, Homebrew, or JVM installations).

### Building the Project
Clone the repository and build the project using Gradle:

```bash
git clone https://github.com/TKILLLL/FozmineSpoof.git
cd FozmineSpoof

# Build the shadowed jar
./gradlew shadowJar

# Run unit tests
./gradlew test
```

The compiled shadowed plugin jar will be generated at:
`fozminespoof-core/build/libs/fozminespoof-core-1.9.2.jar`

---

## 🏗️ Architecture & Development Guidelines

1. **Thread Safety & Bukkit Concurrency:**
   - Never call non-thread-safe Bukkit or NMS APIs from asynchronous threads.
   - Database operations, HTTP requests, LLM completions, and translation queries must execute asynchronously.
   - State mutations (spawning/despawning entities, Bukkit event dispatches, TabList updates) must run on the server's main thread.
   - Use thread-safe collections (`ConcurrentHashMap`, atomic primitives) and immutable unmodifiable snapshots for configuration objects.

2. **NMS Version Isolation:**
   - Keep all NMS-specific code inside the dedicated `fozminespoof-v*` modules.
   - Never import NMS packages into `fozminespoof-core` or `fozminespoof-api`.
   - `fozminespoof-api` defines interfaces and data contracts without any server platform dependencies.

3. **Lifecycle Management:**
   - Ensure all asynchronous tasks, scheduled sync tasks, and database connection pools are cleanly terminated and drained in `onDisable()`.
   - Clear rank weights, ping jitter entries, and bot entity registries gracefully during plugin disabling or reload.

4. **Testing:**
   - Write pure JVM JUnit 5 tests under `fozminespoof-core/src/test/java/` whenever adding utility or business logic.
   - Verify that all unit tests pass before submitting changes.

---

## 📥 Submitting Contributions

1. Fork the repository and create your feature branch (`git checkout -b feature/my-cool-feature`).
2. Commit your changes with clear, descriptive commit messages.
3. Verify that the project compiles cleanly and tests pass.
4. Push to your branch and open a Pull Request against `main`.
