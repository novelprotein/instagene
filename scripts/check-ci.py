from automation import main, script


def check_ci():
    for phase in ("check-build", "check-docs", "check-distributions"):
        print(f"== InstaGene: {phase} ==", flush=True)
        script(phase)
    print("== All local checks passed ==")


if __name__ == "__main__":
    main(check_ci)
