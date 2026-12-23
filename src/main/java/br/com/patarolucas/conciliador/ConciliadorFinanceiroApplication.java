package br.com.patarolucas.conciliador;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.util.Arrays;

@SpringBootApplication
public class ConciliadorFinanceiroApplication {

	public static void main(String[] args) {
		if (Arrays.asList(args).contains("--help")) {
			System.out.println("""
					Conciliador Financeiro

					Uso:
					  java -jar conciliador-financeiro.jar [opções]

					Opções:
					  --help    Exibe esta ajuda e encerra sem iniciar o servidor
					""");
			return;
		}

		SpringApplication.run(ConciliadorFinanceiroApplication.class, args);
	}

}
