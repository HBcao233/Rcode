"""Module docstring with 中文 and 🙂."""

from dataclasses import dataclass


@dataclass
class Greeter:
    name: str
    count: int = 0

    # line comment with 中文 and 🙂
    def greet(self, other: str | None = None) -> str:
        """Docstring of greet."""
        greeting = f"Hello, {self.name}"
        total = self.count + 1
        escaped = "quote \" backslash \\ tab \t 🙂 中文"
        numbers = 0x1F + 1_000 + 3.5 + 1e3
        if other is None:
            return greeting
        elif other == "x":
            print(f"{greeting} and {len(other)}")
        else:
            print(greeting.upper())
        return greeting * total


def main() -> None:
    greeter = Greeter("world")
    print(greeter.greet("you"), greeter.count, MAX_COUNT)


MAX_COUNT = 10
