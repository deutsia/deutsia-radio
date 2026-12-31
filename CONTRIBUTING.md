# Contributing to deutsia radio

Thank you for your interest in contributing!

## How to Contribute

### Reporting Bugs
- Use [GitHub Issues](https://github.com/deutsia/deutsia-radio/issues)
- Include device info, Android version, and steps to reproduce

### Suggesting Features
- Open an issue with the "enhancement" label
- Describe the use case and expected behavior

### Code Contributions
1. Fork the repository
2. Create a feature branch (`git checkout -b feature/your-feature`)
3. Make your changes
4. Run tests: `./gradlew testDebugUnitTest`
   - After a change of the dependencies, renew `app/gradle.lockfile`: `./gradlew :app:dependencies --configuration releaseRuntimeClasspath --write-locks`
5. Submit a pull request

### Code Style
- Follow [Kotlin coding conventions](https://kotlinlang.org/docs/coding-conventions.html)
- Ensure all tests pass before submitting

### Security Vulnerabilities
- **Do NOT open public issues for security vulnerabilities**
- Use [private vulnerability reporting](https://github.com/deutsia/deutsia-radio/security)

## License
By contributing, you agree that your contributions will be licensed under the Apache 2.0 License.
