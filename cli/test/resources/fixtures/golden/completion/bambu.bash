# Completion of bambu for bash.
shopt -s progcomp

# CompWordsContainsArray takes an array and then checks
# if all elements of this array are in the global COMP_WORDS array.
#
# Returns zero (no error) if all elements of the array are in the COMP_WORDS array,
# otherwise returns 1 (error).
function CompWordsContainsArray() {
  declare -a localArray
  localArray=("$@")
  local findme
  for findme in "${localArray[@]}"; do
    if ElementNotInCompWords "$findme"; then return 1; fi
  done
  return 0
}
function ElementNotInCompWords() {
  local findme="$1"
  local element
  for element in "${COMP_WORDS[@]}"; do
    if [[ "$findme" = "$element" ]]; then return 1; fi
  done
  return 0
}

# The `currentPositionalIndex` function calculates the index of the current positional parameter.
#
# currentPositionalIndex takes three parameters:
# the command name,
# a space-separated string with the names of options that take a parameter, and
# a space-separated string with the names of boolean options (that don't take any params).
# When done, this function echos the current positional index to std_out.
#
# Example usage:
# local currIndex=$(currentPositionalIndex "mysubcommand" "$ARG_OPTS" "$FLAG_OPTS")
function currentPositionalIndex() {
  local commandName="$1"
  local optionsWithArgs="$2"
  local booleanOptions="$3"
  local previousWord
  local result=0

  for i in $(seq $((COMP_CWORD - 1)) -1 0); do
    previousWord=${COMP_WORDS[i]}
    if [ "${previousWord}" = "$commandName" ]; then
      break
    fi
    if [[ "${optionsWithArgs}" =~ ${previousWord} ]]; then
      ((result-=2)) # Arg option and its value not counted as positional param
    elif [[ "${booleanOptions}" =~ ${previousWord} ]]; then
      ((result-=1)) # Flag option itself not counted as positional param
    fi
    ((result++))
  done
  echo "$result"
}

# compReplyArray generates a list of completion suggestions based on an array, ensuring all values are properly escaped.
#
# compReplyArray takes a single parameter: the array of options to be displayed
#
# The output is echoed to std_out, one option per line.
#
# Example usage:
# local options=("foo", "bar", "baz")
# local IFS=$'\n'
# COMPREPLY=($(compReplyArray "${options[@]}"))
function compReplyArray() {
  declare -a options
  options=("$@")
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local i
  local quoted
  local optionList=()

  for (( i=0; i<${#options[@]}; i++ )); do
    # Double escape, since we want escaped values, but compgen -W expands the argument
    printf -v quoted %q "${options[i]}"
    quoted=\'${quoted//\'/\'\\\'\'}\'

    optionList[i]=$quoted
  done

  # We also have to add another round of escaping to $curr_word.
  curr_word=${curr_word//\\/\\\\}
  curr_word=${curr_word//\'/\\\'}

  # Actually generate completions.
  local IFS=$'\n'
  echo -e "$(compgen -W "${optionList[*]}" -- "$curr_word")"
}

# Bash completion entry point function.
# _complete_bambu finds which commands and subcommands have been specified
# on the command line and delegates to the appropriate function
# to generate possible options and subcommands for the last specified subcommand.
function _complete_bambu() {
  # Edge case: if command line has no space after subcommand, then don't assume this subcommand is selected (remkop/picocli#1468).
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} setup" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} profile" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} doctor" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} status" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} st" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} tui" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} print" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} inspect" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} pause" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} resume" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} stop" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} speed" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} temp" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} light" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} files" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} mqtt" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} sim" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} config" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} completion" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} version" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} help" ];    then _picocli_bambu; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} profile add" ];    then _picocli_bambu_profile; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} profile list" ];    then _picocli_bambu_profile; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} profile ls" ];    then _picocli_bambu_profile; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} profile use" ];    then _picocli_bambu_profile; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} profile show" ];    then _picocli_bambu_profile; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} profile remove" ];    then _picocli_bambu_profile; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} profile rm" ];    then _picocli_bambu_profile; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} profile set-code" ];    then _picocli_bambu_profile; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} profile trust" ];    then _picocli_bambu_profile; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} temp show" ];    then _picocli_bambu_temp; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} temp set" ];    then _picocli_bambu_temp; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} temp off" ];    then _picocli_bambu_temp; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} temp cooldown" ];    then _picocli_bambu_temp; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} files ls" ];    then _picocli_bambu_files; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} files upload" ];    then _picocli_bambu_files; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} files put" ];    then _picocli_bambu_files; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} files download" ];    then _picocli_bambu_files; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} files get" ];    then _picocli_bambu_files; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} files rm" ];    then _picocli_bambu_files; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} mqtt dump" ];    then _picocli_bambu_mqtt; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} mqtt pushall" ];    then _picocli_bambu_mqtt; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} sim serve" ];    then _picocli_bambu_sim; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} config path" ];    then _picocli_bambu_config; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} config view" ];    then _picocli_bambu_config; return $?; fi
  if [ "${COMP_LINE}" = "${COMP_WORDS[0]} config validate" ];    then _picocli_bambu_config; return $?; fi

  # Find the longest sequence of subcommands and call the bash function for that subcommand.
  local cmds0=(setup)
  local cmds1=(profile)
  local cmds2=(doctor)
  local cmds3=(status)
  local cmds4=(st)
  local cmds5=(tui)
  local cmds6=(print)
  local cmds7=(inspect)
  local cmds8=(pause)
  local cmds9=(resume)
  local cmds10=(stop)
  local cmds11=(speed)
  local cmds12=(temp)
  local cmds13=(light)
  local cmds14=(files)
  local cmds15=(mqtt)
  local cmds16=(sim)
  local cmds17=(config)
  local cmds18=(completion)
  local cmds19=(version)
  local cmds20=(help)
  local cmds21=(profile add)
  local cmds22=(profile list)
  local cmds23=(profile ls)
  local cmds24=(profile use)
  local cmds25=(profile show)
  local cmds26=(profile remove)
  local cmds27=(profile rm)
  local cmds28=(profile set-code)
  local cmds29=(profile trust)
  local cmds30=(temp show)
  local cmds31=(temp set)
  local cmds32=(temp off)
  local cmds33=(temp cooldown)
  local cmds34=(files ls)
  local cmds35=(files upload)
  local cmds36=(files put)
  local cmds37=(files download)
  local cmds38=(files get)
  local cmds39=(files rm)
  local cmds40=(mqtt dump)
  local cmds41=(mqtt pushall)
  local cmds42=(sim serve)
  local cmds43=(config path)
  local cmds44=(config view)
  local cmds45=(config validate)

  if CompWordsContainsArray "${cmds45[@]}"; then _picocli_bambu_config_validate; return $?; fi
  if CompWordsContainsArray "${cmds44[@]}"; then _picocli_bambu_config_view; return $?; fi
  if CompWordsContainsArray "${cmds43[@]}"; then _picocli_bambu_config_path; return $?; fi
  if CompWordsContainsArray "${cmds42[@]}"; then _picocli_bambu_sim_serve; return $?; fi
  if CompWordsContainsArray "${cmds41[@]}"; then _picocli_bambu_mqtt_pushall; return $?; fi
  if CompWordsContainsArray "${cmds40[@]}"; then _picocli_bambu_mqtt_dump; return $?; fi
  if CompWordsContainsArray "${cmds39[@]}"; then _picocli_bambu_files_rm; return $?; fi
  if CompWordsContainsArray "${cmds38[@]}"; then _picocli_bambu_files_get; return $?; fi
  if CompWordsContainsArray "${cmds37[@]}"; then _picocli_bambu_files_download; return $?; fi
  if CompWordsContainsArray "${cmds36[@]}"; then _picocli_bambu_files_put; return $?; fi
  if CompWordsContainsArray "${cmds35[@]}"; then _picocli_bambu_files_upload; return $?; fi
  if CompWordsContainsArray "${cmds34[@]}"; then _picocli_bambu_files_ls; return $?; fi
  if CompWordsContainsArray "${cmds33[@]}"; then _picocli_bambu_temp_cooldown; return $?; fi
  if CompWordsContainsArray "${cmds32[@]}"; then _picocli_bambu_temp_off; return $?; fi
  if CompWordsContainsArray "${cmds31[@]}"; then _picocli_bambu_temp_set; return $?; fi
  if CompWordsContainsArray "${cmds30[@]}"; then _picocli_bambu_temp_show; return $?; fi
  if CompWordsContainsArray "${cmds29[@]}"; then _picocli_bambu_profile_trust; return $?; fi
  if CompWordsContainsArray "${cmds28[@]}"; then _picocli_bambu_profile_setcode; return $?; fi
  if CompWordsContainsArray "${cmds27[@]}"; then _picocli_bambu_profile_rm; return $?; fi
  if CompWordsContainsArray "${cmds26[@]}"; then _picocli_bambu_profile_remove; return $?; fi
  if CompWordsContainsArray "${cmds25[@]}"; then _picocli_bambu_profile_show; return $?; fi
  if CompWordsContainsArray "${cmds24[@]}"; then _picocli_bambu_profile_use; return $?; fi
  if CompWordsContainsArray "${cmds23[@]}"; then _picocli_bambu_profile_ls; return $?; fi
  if CompWordsContainsArray "${cmds22[@]}"; then _picocli_bambu_profile_list; return $?; fi
  if CompWordsContainsArray "${cmds21[@]}"; then _picocli_bambu_profile_add; return $?; fi
  if CompWordsContainsArray "${cmds20[@]}"; then _picocli_bambu_help; return $?; fi
  if CompWordsContainsArray "${cmds19[@]}"; then _picocli_bambu_version; return $?; fi
  if CompWordsContainsArray "${cmds18[@]}"; then _picocli_bambu_completion; return $?; fi
  if CompWordsContainsArray "${cmds17[@]}"; then _picocli_bambu_config; return $?; fi
  if CompWordsContainsArray "${cmds16[@]}"; then _picocli_bambu_sim; return $?; fi
  if CompWordsContainsArray "${cmds15[@]}"; then _picocli_bambu_mqtt; return $?; fi
  if CompWordsContainsArray "${cmds14[@]}"; then _picocli_bambu_files; return $?; fi
  if CompWordsContainsArray "${cmds13[@]}"; then _picocli_bambu_light; return $?; fi
  if CompWordsContainsArray "${cmds12[@]}"; then _picocli_bambu_temp; return $?; fi
  if CompWordsContainsArray "${cmds11[@]}"; then _picocli_bambu_speed; return $?; fi
  if CompWordsContainsArray "${cmds10[@]}"; then _picocli_bambu_stop; return $?; fi
  if CompWordsContainsArray "${cmds9[@]}"; then _picocli_bambu_resume; return $?; fi
  if CompWordsContainsArray "${cmds8[@]}"; then _picocli_bambu_pause; return $?; fi
  if CompWordsContainsArray "${cmds7[@]}"; then _picocli_bambu_inspect; return $?; fi
  if CompWordsContainsArray "${cmds6[@]}"; then _picocli_bambu_print; return $?; fi
  if CompWordsContainsArray "${cmds5[@]}"; then _picocli_bambu_tui; return $?; fi
  if CompWordsContainsArray "${cmds4[@]}"; then _picocli_bambu_st; return $?; fi
  if CompWordsContainsArray "${cmds3[@]}"; then _picocli_bambu_status; return $?; fi
  if CompWordsContainsArray "${cmds2[@]}"; then _picocli_bambu_doctor; return $?; fi
  if CompWordsContainsArray "${cmds1[@]}"; then _picocli_bambu_profile; return $?; fi
  if CompWordsContainsArray "${cmds0[@]}"; then _picocli_bambu_setup; return $?; fi

  # No subcommands were specified; generate completions for the top-level command.
  _picocli_bambu; return $?;
}

# Generates completions for the options and subcommands of the `bambu` command.
function _picocli_bambu() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands="setup profile doctor status st tui print inspect pause resume stop speed temp light files mqtt sim config completion version help"
  local flag_opts="'-h' '--help' '-V' '--version' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `setup` subcommand.
function _picocli_bambu_setup() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--name' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--name')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `profile` subcommand.
function _picocli_bambu_profile() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands="add list ls use show remove rm set-code trust"
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `doctor` subcommand.
function _picocli_bambu_doctor() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--ftp' '--write-test' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `status` subcommand.
function _picocli_bambu_status() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--watch' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--watch')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `st` subcommand.
function _picocli_bambu_st() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--watch' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--watch')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `tui` subcommand.
function _picocli_bambu_tui() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--no-splash' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--screen' '--motion' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local NAME_option_args=("dashboard" "job" "temps" "files" "log") # --screen values
  local LEVEL_option_args=("full" "reduced" "off") # --motion values
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--screen')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${NAME_option_args[@]}" ) )
      return $?
      ;;
    '--motion')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${LEVEL_option_args[@]}" ) )
      return $?
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `print` subcommand.
function _picocli_bambu_print() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--no-ams' '--bed-leveling' '--flow-cali' '--vibration-cali' '--timelapse' '--keep-existing' '--no-upload' '--no-preflight' '--upload-while-printing' '--no-wait' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--plate' '--ams-map' '--bed-type' '--skip-objects' '--remote-name' '--remote-dir' '--wait' '--deadline' '--ack-timeout' '--observe-timeout' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local TYPE_option_args=("auto" "cool_plate" "eng_plate" "hot_plate" "textured_plate") # --bed-type values
  local UNTIL_option_args=("started" "finished") # --wait values
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--plate')
      return
      ;;
    '--ams-map')
      return
      ;;
    '--bed-type')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${TYPE_option_args[@]}" ) )
      return $?
      ;;
    '--skip-objects')
      return
      ;;
    '--remote-name')
      return
      ;;
    '--remote-dir')
      return
      ;;
    '--wait')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${UNTIL_option_args[@]}" ) )
      return $?
      ;;
    '--deadline')
      return
      ;;
    '--ack-timeout')
      return
      ;;
    '--observe-timeout')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local currIndex
    currIndex=$(currentPositionalIndex "print" "${arg_opts}" "${flag_opts}")
    if (( currIndex >= 0 && currIndex <= 0 )); then
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      positionals=$( compgen -f -- "${curr_word}" ) # files
    fi
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `inspect` subcommand.
function _picocli_bambu_inspect() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--objects' '--printer-check' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--plate' '--thumbnail' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--plate')
      return
      ;;
    '--thumbnail')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local currIndex
    currIndex=$(currentPositionalIndex "inspect" "${arg_opts}" "${flag_opts}")
    if (( currIndex >= 0 && currIndex <= 0 )); then
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      positionals=$( compgen -f -- "${curr_word}" ) # files
    fi
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `pause` subcommand.
function _picocli_bambu_pause() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--no-wait' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--ack-timeout' '--observe-timeout' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--ack-timeout')
      return
      ;;
    '--observe-timeout')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `resume` subcommand.
function _picocli_bambu_resume() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--no-wait' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--ack-timeout' '--observe-timeout' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--ack-timeout')
      return
      ;;
    '--observe-timeout')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `stop` subcommand.
function _picocli_bambu_stop() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--no-wait' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--ack-timeout' '--observe-timeout' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--ack-timeout')
      return
      ;;
    '--observe-timeout')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `speed` subcommand.
function _picocli_bambu_speed() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--no-wait' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--ack-timeout' '--observe-timeout' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--ack-timeout')
      return
      ;;
    '--observe-timeout')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac
  local LEVEL_pos_param_args=("silent" "standard" "sport" "ludicrous") # 0-0 values

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local currIndex
    currIndex=$(currentPositionalIndex "speed" "${arg_opts}" "${flag_opts}")
    if (( currIndex >= 0 && currIndex <= 0 )); then
      positionals=$( compReplyArray "${LEVEL_pos_param_args[@]}" )
    fi
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `temp` subcommand.
function _picocli_bambu_temp() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands="show set off cooldown"
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `light` subcommand.
function _picocli_bambu_light() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--no-wait' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--ack-timeout' '--observe-timeout' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--ack-timeout')
      return
      ;;
    '--observe-timeout')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac
  local ACTION_pos_param_args=("show" "on" "off" "toggle" "flash") # 0-0 values

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local currIndex
    currIndex=$(currentPositionalIndex "light" "${arg_opts}" "${flag_opts}")
    if (( currIndex >= 0 && currIndex <= 0 )); then
      positionals=$( compReplyArray "${ACTION_pos_param_args[@]}" )
    fi
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `files` subcommand.
function _picocli_bambu_files() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands="ls upload put download get rm"
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `mqtt` subcommand.
function _picocli_bambu_mqtt() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands="dump pushall"
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `sim` subcommand.
function _picocli_bambu_sim() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands="serve"
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `config` subcommand.
function _picocli_bambu_config() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands="path view validate"
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `completion` subcommand.
function _picocli_bambu_completion() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac
  local SHELL_pos_param_args=("bash" "zsh") # 0-0 values

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local currIndex
    currIndex=$(currentPositionalIndex "completion" "${arg_opts}" "${flag_opts}")
    if (( currIndex >= 0 && currIndex <= 0 )); then
      positionals=$( compReplyArray "${SHELL_pos_param_args[@]}" )
    fi
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `version` subcommand.
function _picocli_bambu_version() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `help` subcommand.
function _picocli_bambu_help() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `add` subcommand.
function _picocli_bambu_profile_add() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--use' '--no-verify' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--model' '--store' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local CODE_option_args=("N1" "N2S") # --model values
  local WHERE_option_args=("keyring" "file" "none") # --store values
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--model')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${CODE_option_args[@]}" ) )
      return $?
      ;;
    '--store')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHERE_option_args[@]}" ) )
      return $?
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `list` subcommand.
function _picocli_bambu_profile_list() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `ls` subcommand.
function _picocli_bambu_profile_ls() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `use` subcommand.
function _picocli_bambu_profile_use() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `show` subcommand.
function _picocli_bambu_profile_show() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--reveal-serial' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `remove` subcommand.
function _picocli_bambu_profile_remove() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `rm` subcommand.
function _picocli_bambu_profile_rm() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `set-code` subcommand.
function _picocli_bambu_profile_setcode() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--store' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local WHERE_option_args=("keyring" "file") # --store values
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--store')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHERE_option_args[@]}" ) )
      return $?
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `trust` subcommand.
function _picocli_bambu_profile_trust() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--reset' '--show' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `show` subcommand.
function _picocli_bambu_temp_show() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `set` subcommand.
function _picocli_bambu_temp_set() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--no-wait' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--nozzle' '--bed' '--via' '--ack-timeout' '--observe-timeout' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local PATH_option_args=("auto" "command" "gcode") # --via values
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--nozzle')
      return
      ;;
    '--bed')
      return
      ;;
    '--via')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${PATH_option_args[@]}" ) )
      return $?
      ;;
    '--ack-timeout')
      return
      ;;
    '--observe-timeout')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `off` subcommand.
function _picocli_bambu_temp_off() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--no-wait' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--ack-timeout' '--observe-timeout' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--ack-timeout')
      return
      ;;
    '--observe-timeout')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `cooldown` subcommand.
function _picocli_bambu_temp_cooldown() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--no-wait' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--ack-timeout' '--observe-timeout' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--ack-timeout')
      return
      ;;
    '--observe-timeout')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `ls` subcommand.
function _picocli_bambu_files_ls() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '-l' '--long' '-a' '--all' '-r' '--reverse' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--sort' '--type' '--glob' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local KEY_option_args=("name" "size" "time") # --sort values
  local TYPE_option_args=("3mf" "gcode" "video" "image" "all") # --type values
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--sort')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${KEY_option_args[@]}" ) )
      return $?
      ;;
    '--type')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${TYPE_option_args[@]}" ) )
      return $?
      ;;
    '--glob')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `upload` subcommand.
function _picocli_bambu_files_upload() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--keep-existing' '--while-printing' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--to' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--to')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `put` subcommand.
function _picocli_bambu_files_put() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--keep-existing' '--while-printing' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--to' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--to')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `download` subcommand.
function _picocli_bambu_files_download() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--overwrite' '--no-verify' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--to' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--to')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `get` subcommand.
function _picocli_bambu_files_get() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--overwrite' '--no-verify' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--to' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--to')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `rm` subcommand.
function _picocli_bambu_files_rm() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--glob' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `dump` subcommand.
function _picocli_bambu_mqtt_dump() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--overwrite' '--no-redact' '--redact-names' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--save' '--record' '--duration' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--save')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--record')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--duration')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `pushall` subcommand.
function _picocli_bambu_mqtt_pushall() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `serve` subcommand.
function _picocli_bambu_sim_serve() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'--scenario' '--dev-mode' '--port-file' '--speed' '-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local NAME_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --scenario values
  local onoff_option_args=("on" "off") # --dev-mode values
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '--scenario')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${NAME_option_args[@]}" ) )
      return $?
      ;;
    '--dev-mode')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${onoff_option_args[@]}" ) )
      return $?
      ;;
    '--port-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--speed')
      return
      ;;
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `path` subcommand.
function _picocli_bambu_config_path() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--all' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `view` subcommand.
function _picocli_bambu_config_view() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--defaults' '--origin' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

# Generates completions for the options and subcommands of the `validate` subcommand.
function _picocli_bambu_config_validate() {
  # Get completion data
  local curr_word=${COMP_WORDS[COMP_CWORD]}
  local prev_word=${COMP_WORDS[COMP_CWORD-1]}

  local commands=""
  local flag_opts="'-h' '--help' '--access-code' '--access-code-stdin' '--allow-insecure-permissions' '--json' '--no-color' '--ascii' '--redact' '-q' '--quiet' '-v' '--verbose' '--debug' '-y' '--yes' '--no-input' '-n' '--dry-run' '--offline' '--force' '--while-paused'"
  local arg_opts="'-p' '--printer' '--profile' '--host' '--serial' '--access-code-file' '--tls' '--tls-pin' '--config' '-o' '--output' '--field' '--color' '--timeout' '--demo' '--demo-speed' '--replay'"
  local MODE_option_args=("ca" "pin" "insecure") # --tls values
  local FORMAT_option_args=("human" "wide" "plain" "json" "ndjson" "raw") # --output values
  local WHEN_option_args=("auto" "always" "never") # --color values
  local SCENARIO_option_args=("benchy" "idle" "monitor-only" "runout" "first-layer-fail" "flaky-wifi" "legacy-firmware") # --demo values

  type compopt &>/dev/null && compopt +o default

  case ${prev_word} in
    '-p'|'--printer'|'--profile')
      return
      ;;
    '--host')
      return
      ;;
    '--serial')
      return
      ;;
    '--access-code-file')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '--tls')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${MODE_option_args[@]}" ) )
      return $?
      ;;
    '--tls-pin')
      return
      ;;
    '--config')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
    '-o'|'--output')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${FORMAT_option_args[@]}" ) )
      return $?
      ;;
    '--field')
      return
      ;;
    '--color')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${WHEN_option_args[@]}" ) )
      return $?
      ;;
    '--timeout')
      return
      ;;
    '--demo')
      local IFS=$'\n'
      COMPREPLY=( $( compReplyArray "${SCENARIO_option_args[@]}" ) )
      return $?
      ;;
    '--demo-speed')
      return
      ;;
    '--replay')
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      COMPREPLY=( $( compgen -f -- "${curr_word}" ) ) # files
      return $?
      ;;
  esac

  if [[ "${curr_word}" == -* ]]; then
    COMPREPLY=( $(compgen -W "${flag_opts} ${arg_opts}" -- "${curr_word}") )
  else
    local positionals=""
    local currIndex
    currIndex=$(currentPositionalIndex "validate" "${arg_opts}" "${flag_opts}")
    if (( currIndex >= 0 && currIndex <= 0 )); then
      local IFS=$'\n'
      type compopt &>/dev/null && compopt -o filenames
      positionals=$( compgen -f -- "${curr_word}" ) # files
    fi
    local IFS=$'\n'
    COMPREPLY=( $(compgen -W "${commands// /$'\n'}${IFS}${positionals}" -- "${curr_word}") )
  fi
}

complete -F _complete_bambu -o default bambu
