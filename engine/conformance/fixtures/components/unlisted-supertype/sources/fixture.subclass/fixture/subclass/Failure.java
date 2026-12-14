package fixture.subclass;

final class Failure extends Exception {
  Failure() {
    super("refused");
  }
}
