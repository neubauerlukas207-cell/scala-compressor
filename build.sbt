ThisBuild / scalaVersion := "3.10.1"
ThisBuild / organization := "io.github.scmp"
ThisBuild / version := "1.0.0"

lazy val root = (project in file("."))
  .settings(
    name := "scala-compressor",
    scalacOptions ++= Seq("-deprecation", "-feature", "-unchecked", "-Wunused:all", "-Werror"),
    libraryDependencies ++= Seq(
      "org.scalameta" %% "munit" % "1.3.6" % Test,
      "org.scalameta" %% "munit-scalacheck" % "1.3.1" % Test
    ),
    Compile / mainClass := Some("compressor.cli.Main"),
    assembly / mainClass := Some("compressor.cli.Main"),
    assembly / assemblyJarName := "scmp.jar",
    Test / fork := true,
    Test / javaOptions += "-Xss4m"
  )
