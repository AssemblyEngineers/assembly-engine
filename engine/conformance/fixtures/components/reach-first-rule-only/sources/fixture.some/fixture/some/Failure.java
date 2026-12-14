package fixture.some;

final class Failure extends Exception {
  Failure() {
    super("refused");
  }
}
